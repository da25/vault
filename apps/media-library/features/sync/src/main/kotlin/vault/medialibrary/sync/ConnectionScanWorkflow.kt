package vault.medialibrary.sync

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonProperty
import io.temporal.activity.ActivityCancellationType
import io.temporal.activity.ActivityOptions
import io.temporal.common.RetryOptions
import io.temporal.failure.ActivityFailure
import io.temporal.failure.CanceledFailure
import io.temporal.workflow.Workflow
import io.temporal.workflow.WorkflowInterface
import io.temporal.workflow.WorkflowMethod
import vault.medialibrary.inventory.ScanScope
import java.time.Duration

data class ScannedConnection
@JsonCreator
constructor(
    @param:JsonProperty("scope")
    val scope: ScanScope,
    @param:JsonProperty("removed")
    val removed: Long = 0,
)

@WorkflowInterface
interface ConnectionScanWorkflow {
    @WorkflowMethod
    fun scan(scope: ScanScope): ScannedConnection
}

// No Spring bean, clock, HTTP client or database access: only replayable Activity commands.
class ConnectionScanWorkflowImpl : ConnectionScanWorkflow {
    override fun scan(scope: ScanScope): ScannedConnection {
        val request = scope.request
        val shortOptions =
            ActivityOptions
                .newBuilder()
                .setStartToCloseTimeout(Duration.ofSeconds(45))
                .setRetryOptions(
                    RetryOptions
                        .newBuilder()
                        .setMaximumAttempts(5)
                        .build(),
                ).build()
        val operations = Workflow.newActivityStub(InventoryOperations::class.java, shortOptions)
        var primaryFailure: RuntimeException? = null
        val removed: Long
        try {
            operations.initialize(scope)
            val policy = request.policy
            val scan =
                Workflow.newActivityStub(
                    InventoryOperations::class.java,
                    ActivityOptions
                        .newBuilder()
                        .setStartToCloseTimeout(policy.attemptTimeout)
                        .setScheduleToCloseTimeout(policy.totalTimeout)
                        .setHeartbeatTimeout(policy.heartbeatTimeout)
                        .setCancellationType(ActivityCancellationType.WAIT_CANCELLATION_COMPLETED)
                        .setRetryOptions(
                            RetryOptions
                                .newBuilder()
                                .setMaximumAttempts(policy.maxAttempts)
                                .build(),
                        ).build(),
                )
            removed = scan.scan(scope)
        } catch (error: RuntimeException) {
            val cancellation = if (error is ActivityFailure) {
                error.cause as? CanceledFailure
            } else {
                null
            }
            primaryFailure = cancellation ?: error
            throw primaryFailure
        } finally {
            // Cancellation must not cancel the operation that revokes this execution's write permission.
            try {
                Workflow
                    .newDetachedCancellationScope {
                        Workflow
                            .newActivityStub(
                                InventoryOperations::class.java,
                                shortOptions
                                    .toBuilder()
                                    .setScheduleToCloseTimeout(request.policy.cleanupTimeout)
                                    .setRetryOptions(
                                        RetryOptions
                                            .newBuilder()
                                            .setMaximumInterval(Duration.ofSeconds(30))
                                            .build(),
                                    ).build(),
                            ).close(scope)
                    }.run()
            } catch (cleanup: ActivityFailure) {
                // Both Activity failures remain in history; cleanup must not replace the original outcome.
                val original = primaryFailure ?: throw cleanup
                original.addSuppressed(cleanup)
                Workflow
                    .getLogger(ConnectionScanWorkflowImpl::class.java)
                    .error("Inventory cleanup failed; preserving the original scan failure or cancellation", cleanup)
            }
        }
        return ScannedConnection(scope, removed)
    }
}
