package vault.medialibrary.sync

import io.github.oshai.kotlinlogging.KotlinLogging
import io.temporal.api.enums.v1.WorkflowExecutionStatus
import io.temporal.api.enums.v1.WorkflowIdConflictPolicy
import io.temporal.api.enums.v1.WorkflowIdReusePolicy
import io.temporal.client.WorkflowClient
import io.temporal.client.WorkflowExecutionAlreadyStarted
import io.temporal.client.WorkflowNotFoundException
import io.temporal.client.WorkflowOptions
import io.temporal.client.WorkflowTargetOptions
import org.springframework.stereotype.Service
import vault.medialibrary.connection.ConnectionNotFound
import vault.medialibrary.identification.IdentificationPolicy
import vault.medialibrary.identification.IdentificationSummary
import vault.medialibrary.inventory.InventoryRepository
import vault.medialibrary.inventory.ScanPolicy
import vault.medialibrary.inventory.ScanRequest
import java.time.Clock
import java.time.Duration
import java.util.UUID
import java.util.concurrent.TimeUnit

private val logger = KotlinLogging.logger {}

@Service
internal class SyncService(
    private val client: WorkflowClient,
    private val inventory: InventoryRepository,
    private val policy: ScanPolicy,
    private val settings: SyncSettings,
    private val identification: IdentificationPolicy,
    private val clock: Clock,
) {
    fun start(userId: UUID, connectionIds: Set<UUID>?): SyncStarted {
        val requests =
            if (connectionIds == null) {
                inventory.allScanRequests(userId, policy).also {
                    if (it.isEmpty()) {
                        throw ConnectionNotFound()
                    }
                }
            } else {
                inventory.scanRequests(userId, connectionIds, policy)
            }
        return startRequests(userId, requests)
    }

    /** Starts a background sync for all active connections unless one is already running or finished within cooldown. */
    fun autoStart(userId: UUID): SyncStarted? {
        val target =
            WorkflowTargetOptions
                .newBuilder()
                .setWorkflowId(syncWorkflowId(userId))
                .build()
        val existing =
            try {
                client.newUntypedWorkflowStub(target).describe()
            } catch (_: WorkflowNotFoundException) {
                null
            }
        if (existing != null) {
            if (existing.status == WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_RUNNING ||
                existing.status == WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_CONTINUED_AS_NEW
            ) {
                return SyncStarted(UUID.fromString(existing.execution.runId))
            }
            if (existing.status == WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_COMPLETED) {
                val closedAt = existing.closeTime
                if (closedAt != null && Duration.between(closedAt, clock.instant()) < settings.autoSyncCooldown) {
                    return null
                }
            }
        }
        val requests = inventory.allScanRequests(userId, policy)
        if (requests.isEmpty()) {
            return null
        }
        return try {
            startRequests(userId, requests)
        } catch (ex: WorkflowExecutionAlreadyStarted) {
            SyncStarted(UUID.fromString(ex.execution.runId))
        }
    }

    private fun startRequests(userId: UUID, requests: List<ScanRequest>): SyncStarted {
        val command =
            SyncCommand(
                connections = requests,
                concurrency = settings.connectionConcurrency,
                identification = identification,
            )
        val workflow =
            client.newWorkflowStub(
                SyncWorkflow::class.java,
                WorkflowOptions
                    .newBuilder()
                    .setWorkflowId(syncWorkflowId(userId))
                    .setTaskQueue(settings.taskQueue)
                    .setWorkflowIdConflictPolicy(WorkflowIdConflictPolicy.WORKFLOW_ID_CONFLICT_POLICY_FAIL)
                    .setWorkflowIdReusePolicy(WorkflowIdReusePolicy.WORKFLOW_ID_REUSE_POLICY_ALLOW_DUPLICATE)
                    .build(),
            )
        val execution = WorkflowClient.start(workflow::sync, command)
        logger.atInfo {
            message = "Sync accepted by Temporal"
            payload =
                mapOf(
                    "workflowId" to execution.workflowId,
                    "runId" to execution.runId,
                    "connections" to requests.map { it.connectionId },
                )
        }
        return SyncStarted(UUID.fromString(execution.runId))
    }

    fun cancel(userId: UUID, runId: UUID) {
        // Require a pinned run: never cancel a replacement execution through a stale browser request.
        client
            .newUntypedWorkflowStub(
                WorkflowTargetOptions
                    .newBuilder()
                    .setWorkflowId(syncWorkflowId(userId))
                    .setRunId(runId.toString())
                    .build(),
            ).cancel()
    }

    fun current(userId: UUID, runId: UUID?): SyncStatus {
        val target =
            WorkflowTargetOptions
                .newBuilder()
                .setWorkflowId(syncWorkflowId(userId))
                .apply {
                    if (runId != null) {
                        setRunId(runId.toString())
                    }
                }.build()
        val description = client.newUntypedWorkflowStub(target).describe()
        val result =
            if (description.status == WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_COMPLETED) {
                // Pin the described run: a subsequent manual sync must not change which result we read.
                client
                    .newUntypedWorkflowStub(
                        WorkflowTargetOptions
                            .newBuilder()
                            .setWorkflowId(description.execution.workflowId)
                            .setRunId(description.execution.runId)
                            .build(),
                    ).getResult(
                        settings.resultTimeout.toMillis(),
                        TimeUnit.MILLISECONDS,
                        IdentificationSummary::class.java,
                    )
            } else {
                null
            }
        return SyncStatus(UUID.fromString(description.execution.runId), state(description.status), result)
    }

    private fun state(status: WorkflowExecutionStatus): SyncState = when (status) {
        WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_RUNNING,
        WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_CONTINUED_AS_NEW,
        -> SyncState.RUNNING

        WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_PAUSED -> SyncState.PAUSED

        WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_COMPLETED -> SyncState.COMPLETED

        WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_FAILED -> SyncState.FAILED

        WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_CANCELED -> SyncState.CANCELED

        WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_TERMINATED -> SyncState.TERMINATED

        WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_TIMED_OUT -> SyncState.TIMED_OUT

        else -> throw IllegalStateException("Unsupported Temporal workflow status")
    }
}
