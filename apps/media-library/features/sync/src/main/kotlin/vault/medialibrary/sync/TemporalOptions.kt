package vault.medialibrary.sync

import io.temporal.activity.ActivityCancellationType
import io.temporal.activity.ActivityOptions
import io.temporal.api.enums.v1.ParentClosePolicy
import io.temporal.api.enums.v1.ScheduleOverlapPolicy
import io.temporal.api.enums.v1.WorkflowIdReusePolicy
import io.temporal.client.WorkflowOptions
import io.temporal.client.WorkflowTargetOptions
import io.temporal.client.schedules.ScheduleOptions
import io.temporal.client.schedules.SchedulePolicy
import io.temporal.common.RetryOptions
import io.temporal.workflow.ChildWorkflowCancellationType
import io.temporal.workflow.ChildWorkflowOptions
import vault.medialibrary.identification.IdentificationPolicy
import vault.medialibrary.inventory.ScanPolicy
import java.time.Duration
import java.util.UUID

internal val DEFAULT_RETRY_OPTIONS: RetryOptions =
    RetryOptions
        .newBuilder()
        .setMaximumAttempts(5)
        .build()

internal val CLEANUP_RETRY_OPTIONS: RetryOptions =
    RetryOptions
        .newBuilder()
        .setMaximumInterval(Duration.ofSeconds(30))
        .build()

internal val SHORT_INVENTORY_ACTIVITY_OPTIONS: ActivityOptions =
    ActivityOptions
        .newBuilder()
        .setStartToCloseTimeout(Duration.ofSeconds(45))
        .setRetryOptions(DEFAULT_RETRY_OPTIONS)
        .build()

internal val IDENTIFICATION_SELECTION_ACTIVITY_OPTIONS: ActivityOptions =
    ActivityOptions
        .newBuilder()
        .setStartToCloseTimeout(Duration.ofSeconds(30))
        .setRetryOptions(DEFAULT_RETRY_OPTIONS)
        .build()

internal val MAINTENANCE_ACTIVITY_OPTIONS: ActivityOptions =
    ActivityOptions
        .newBuilder()
        .setStartToCloseTimeout(Duration.ofSeconds(30))
        .setScheduleToCloseTimeout(Duration.ofMinutes(2))
        .setRetryOptions(DEFAULT_RETRY_OPTIONS)
        .build()

internal val STALE_ENTRY_PURGE_ACTIVITY_OPTIONS: ActivityOptions =
    ActivityOptions
        .newBuilder()
        .setStartToCloseTimeout(Duration.ofSeconds(30))
        .setScheduleToCloseTimeout(Duration.ofMinutes(10))
        .setRetryOptions(DEFAULT_RETRY_OPTIONS)
        .build()

internal val SIMKL_BACKFILL_ACTIVITY_OPTIONS: ActivityOptions =
    ActivityOptions
        .newBuilder()
        .setStartToCloseTimeout(Duration.ofMinutes(2))
        .setScheduleToCloseTimeout(Duration.ofMinutes(30))
        .setRetryOptions(DEFAULT_RETRY_OPTIONS)
        .build()

internal val EMPTY_SCHEDULE_OPTIONS: ScheduleOptions =
    ScheduleOptions.newBuilder().build()

internal val SKIP_OVERLAP_SCHEDULE_POLICY: SchedulePolicy =
    SchedulePolicy
        .newBuilder()
        .setOverlap(ScheduleOverlapPolicy.SCHEDULE_OVERLAP_POLICY_SKIP)
        .build()

internal fun scanActivityOptions(policy: ScanPolicy): ActivityOptions = ActivityOptions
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
    ).build()

internal fun scanCleanupActivityOptions(policy: ScanPolicy): ActivityOptions = SHORT_INVENTORY_ACTIVITY_OPTIONS
    .toBuilder()
    .setScheduleToCloseTimeout(policy.cleanupTimeout)
    .setRetryOptions(CLEANUP_RETRY_OPTIONS)
    .build()

internal fun identificationActivityOptions(policy: IdentificationPolicy): ActivityOptions = ActivityOptions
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
    ).build()

internal fun childWorkflowOptions(workflowId: String, taskQueue: String): ChildWorkflowOptions = ChildWorkflowOptions
    .newBuilder()
    .setWorkflowId(workflowId)
    .setTaskQueue(taskQueue)
    .setParentClosePolicy(ParentClosePolicy.PARENT_CLOSE_POLICY_REQUEST_CANCEL)
    .setCancellationType(ChildWorkflowCancellationType.WAIT_CANCELLATION_COMPLETED)
    .build()

internal fun syncWorkflowOptions(userId: UUID, connectionId: UUID, taskQueue: String): WorkflowOptions = WorkflowOptions
    .newBuilder()
    .setWorkflowId(connectionSyncWorkflowId(userId, connectionId))
    .setTaskQueue(taskQueue)
    .setMemo(mapOf(SYNC_MEMO_CONNECTION_ID to connectionId.toString()))
    .setWorkflowIdReusePolicy(WorkflowIdReusePolicy.WORKFLOW_ID_REUSE_POLICY_ALLOW_DUPLICATE)
    .build()

internal fun scheduledWorkflowOptions(workflowId: String, taskQueue: String): WorkflowOptions = WorkflowOptions
    .newBuilder()
    .setWorkflowId(workflowId)
    .setTaskQueue(taskQueue)
    .build()

internal fun workflowTarget(workflowId: String, runId: String? = null): WorkflowTargetOptions = WorkflowTargetOptions
    .newBuilder()
    .setWorkflowId(workflowId)
    .apply {
        if (runId != null) {
            setRunId(runId)
        }
    }.build()
