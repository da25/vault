package vault.medialibrary.sync.execution

import io.github.oshai.kotlinlogging.KotlinLogging
import io.grpc.StatusRuntimeException
import io.temporal.client.WorkflowClient
import io.temporal.client.WorkflowServiceException
import org.springframework.stereotype.Service
import vault.medialibrary.inventory.persistence.InventoryScanRepository
import vault.medialibrary.sync.Sync
import vault.medialibrary.sync.SyncState
import vault.medialibrary.sync.temporal.SyncProperties
import vault.medialibrary.sync.temporal.syncWorkflowOptions
import vault.medialibrary.sync.workflows.ConnectionSyncCommand
import vault.medialibrary.sync.workflows.ConnectionSyncWorkflow
import java.time.Clock
import java.util.UUID

private val logger = KotlinLogging.logger {}

enum class SyncStartIssue { REAUTHORIZATION_REQUIRED, UNCONFIRMED }

data class SyncStartFailure(
    val connectionId: UUID,
    val reason: SyncStartIssue,
)

data class SyncSubmission(
    val items: List<Sync>,
    val failures: List<SyncStartFailure>,
)

@Service
internal class SyncCommands(
    private val client: WorkflowClient,
    private val inventory: InventoryScanRepository,
    private val settings: SyncProperties,
    private val queries: SyncQueries,
    private val clock: Clock,
) {
    fun start(userId: UUID, connectionIds: Set<UUID>): SyncSubmission {
        // Resolve ownership of the entire selection before issuing any side effects.
        val targets = inventory.scanTargets(userId, connectionIds)
        val accepted = mutableListOf<Sync>()
        val failures = mutableListOf<SyncStartFailure>()
        for (target in targets) {
            val id = target.connectionId
            if (target.requiresReauthorization) {
                failures.add(SyncStartFailure(id, SyncStartIssue.REAUTHORIZATION_REQUIRED))
                continue
            }
            try {
                accepted.add(submit(userId, id))
            } catch (error: RuntimeException) {
                if (error !is WorkflowServiceException && error !is StatusRuntimeException) {
                    throw error
                }
                // A lost response does not prove that the server rejected the signal.
                logger.warn { "Sync submission unconfirmed for $id (${error.javaClass.simpleName})" }
                failures.add(SyncStartFailure(id, SyncStartIssue.UNCONFIRMED))
            }
        }
        return SyncSubmission(accepted, failures)
    }

    private fun submit(userId: UUID, connectionId: UUID): Sync {
        val command = ConnectionSyncCommand(userId, connectionId, settings.identificationTaskQueue)
        val workflow =
            client.newWorkflowStub(
                ConnectionSyncWorkflow::class.java,
                syncWorkflowOptions(userId, connectionId, settings.taskQueue),
            )
        val batch = client.newSignalWithStartRequest()
        batch.add(workflow::sync, command)
        batch.add(workflow::requestResync)
        val execution = client.signalWithStart(batch)
        logger.atInfo {
            message = "Connection sync accepted by Temporal"
            payload =
                mapOf(
                    "workflowId" to execution.workflowId,
                    "runId" to execution.runId,
                    "connectionId" to connectionId,
                )
        }
        return Sync(
            id = UUID.fromString(execution.runId),
            connectionId = connectionId,
            status = SyncState.RUNNING,
            startedAt = clock.instant(),
            finishedAt = null,
            result = null,
        )
    }

    fun cancel(userId: UUID, connectionId: UUID, id: UUID): Sync {
        val run = queries.ownedRun(userId, connectionId, id)
        run.cancel()
        return queries.describe(run, connectionId)
    }
}
