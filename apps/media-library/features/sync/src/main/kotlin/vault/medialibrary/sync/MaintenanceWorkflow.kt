package vault.medialibrary.sync

import io.temporal.activity.ActivityOptions
import io.temporal.common.RetryOptions
import io.temporal.workflow.Workflow
import io.temporal.workflow.WorkflowInterface
import io.temporal.workflow.WorkflowMethod
import java.time.Duration

internal const val EXPIRED_AUTHORIZATIONS_SCHEDULE_ID =
    "media-library/maintenance/purge-expired-authorizations"
internal const val EXPIRED_AUTHORIZATIONS_WORKFLOW_ID =
    "media-library/maintenance/purge-expired-authorizations"

@WorkflowInterface
interface MaintenanceWorkflow {
    @WorkflowMethod
    fun purgeExpiredAuthorizations(): Int
}

class MaintenanceWorkflowImpl : MaintenanceWorkflow {
    private val operations: MaintenanceOperations =
        Workflow.newActivityStub(
            MaintenanceOperations::class.java,
            ActivityOptions
                .newBuilder()
                .setStartToCloseTimeout(Duration.ofSeconds(30))
                .setScheduleToCloseTimeout(Duration.ofMinutes(2))
                .setRetryOptions(RetryOptions.newBuilder().setMaximumAttempts(5).build())
                .build(),
        )

    override fun purgeExpiredAuthorizations(): Int = operations.purgeExpiredAuthorizations()
}
