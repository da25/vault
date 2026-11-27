package vault.medialibrary.sync

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonProperty
import io.temporal.activity.ActivityOptions
import io.temporal.api.enums.v1.ParentClosePolicy
import io.temporal.common.RetryOptions
import io.temporal.failure.CanceledFailure
import io.temporal.workflow.Async
import io.temporal.workflow.ChildWorkflowCancellationType
import io.temporal.workflow.ChildWorkflowOptions
import io.temporal.workflow.Workflow
import io.temporal.workflow.WorkflowInterface
import io.temporal.workflow.WorkflowMethod
import vault.medialibrary.identification.IdentificationPolicy
import vault.medialibrary.identification.IdentificationSummary
import vault.medialibrary.inventory.ScanRequest
import vault.medialibrary.inventory.ScanScope
import java.time.Duration
import java.util.UUID

fun syncWorkflowId(userId: UUID): String = "media-library/sync/$userId"

data class SyncCommand
@JsonCreator
constructor(
    @param:JsonProperty("connections")
    val connections: List<ScanRequest>,
    @param:JsonProperty("concurrency")
    val concurrency: Int,
    @param:JsonProperty("identification")
    val identification: IdentificationPolicy,
) {
    init {
        require(connections.isNotEmpty() && connections.size <= 100)
        require(
            connections
                .map { it.userId }
                .distinct()
                .size == 1,
        )
        require(
            connections
                .map { it.connectionId }
                .distinct()
                .size == connections.size,
        )
        require(concurrency in 1..16)
    }
}

@WorkflowInterface
interface SyncWorkflow {
    @WorkflowMethod
    fun sync(command: SyncCommand): IdentificationSummary
}

class SyncWorkflowImpl : SyncWorkflow {
    override fun sync(command: SyncCommand): IdentificationSummary {
        val info = Workflow.getInfo()
        // Children inherit authority; delayed children must never mint a newer epoch.
        val operations =
            Workflow.newActivityStub(
                InventoryOperations::class.java,
                ActivityOptions
                    .newBuilder()
                    .setStartToCloseTimeout(Duration.ofSeconds(45))
                    .setRetryOptions(
                        RetryOptions
                            .newBuilder()
                            .setMaximumAttempts(5)
                            .build(),
                    ).build(),
            )
        val epoch = operations.allocateEpoch()
        Workflow.upsertMemo(mapOf("syncEpoch" to epoch))
        val scanned = mutableListOf<ScannedConnection>()
        for (batch in command.connections
            .sortedBy { it.connectionId }
            .chunked(command.concurrency)) {
            val children =
                batch.map { request ->
                    val child =
                        Workflow.newChildWorkflowStub(
                            ConnectionScanWorkflow::class.java,
                            ChildWorkflowOptions
                                .newBuilder()
                                .setWorkflowId("${info.workflowId}/${info.firstExecutionRunId}/${request.connectionId}")
                                .setTaskQueue(info.taskQueue)
                                .setParentClosePolicy(ParentClosePolicy.PARENT_CLOSE_POLICY_REQUEST_CANCEL)
                                .setCancellationType(ChildWorkflowCancellationType.WAIT_CANCELLATION_COMPLETED)
                                .build(),
                        )
                    Async.function(child::scan, ScanScope(request, epoch))
                }
            // Settle every child in this window before failing; do not abandon siblings on the first error.
            var failure: RuntimeException? = null
            for (child in children) {
                try {
                    scanned.add(child.get())
                } catch (error: RuntimeException) {
                    failure = mergeFailure(failure, error)
                }
            }
            failure?.let { throw it }
        }
        val policy = command.identification
        val removed = scanned.sumOf { it.removed }
        return scanned.fold(IdentificationSummary(removed = removed)) { summary, item ->
            val identifier =
                Workflow.newChildWorkflowStub(
                    IdentificationWorkflow::class.java,
                    ChildWorkflowOptions
                        .newBuilder()
                        .setWorkflowId(
                            "${info.workflowId}/${info.firstExecutionRunId}/${item.scope.request.connectionId}/identify",
                        ).setTaskQueue(info.taskQueue)
                        .setParentClosePolicy(ParentClosePolicy.PARENT_CLOSE_POLICY_REQUEST_CANCEL)
                        .setCancellationType(ChildWorkflowCancellationType.WAIT_CANCELLATION_COMPLETED)
                        .build(),
                )
            summary + identifier.identify(IdentificationBatch(item.scope, policy))
        }
    }

    /** Associative failure merge prioritizing cancellation over the earliest non-cancellation failure. */
    private fun mergeFailure(current: RuntimeException?, next: RuntimeException): RuntimeException {
        val cancellation = next as? CanceledFailure ?: next.cause as? CanceledFailure
        return cancellation ?: current ?: next
    }
}
