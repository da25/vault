package vault.medialibrary.sync.temporal

import io.temporal.activity.ActivityCancellationType
import io.temporal.activity.ActivityOptions
import io.temporal.common.RetryOptions
import vault.medialibrary.identification.IdentificationPolicy
import vault.medialibrary.inventory.ScanPolicy
import java.time.Duration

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

internal fun scanCleanupActivityOptions(policy: ScanPolicy): ActivityOptions = SHORT_INVENTORY_ACTIVITY_OPTIONS
    .toBuilder()
    .setScheduleToCloseTimeout(policy.cleanupTimeout)
    .setRetryOptions(CLEANUP_RETRY_OPTIONS)
    .build()

internal fun scanActivityOptions(policy: ScanPolicy): ActivityOptions =
    heartbeatActivity(policy.attemptTimeout, policy.totalTimeout, policy.heartbeatTimeout, policy.maxAttempts)

internal fun identificationActivityOptions(policy: IdentificationPolicy): ActivityOptions =
    heartbeatActivity(policy.attemptTimeout, policy.totalTimeout, policy.heartbeatTimeout, policy.maxAttempts)

private fun heartbeatActivity(
    attempt: Duration,
    total: Duration,
    heartbeat: Duration,
    maxAttempts: Int,
): ActivityOptions = ActivityOptions
    .newBuilder()
    .setStartToCloseTimeout(attempt)
    .setScheduleToCloseTimeout(total)
    .setHeartbeatTimeout(heartbeat)
    .setCancellationType(ActivityCancellationType.WAIT_CANCELLATION_COMPLETED)
    .setRetryOptions(RetryOptions.newBuilder().setMaximumAttempts(maxAttempts).build())
    .build()
