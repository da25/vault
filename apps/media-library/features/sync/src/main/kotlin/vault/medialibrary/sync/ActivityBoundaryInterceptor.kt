package vault.medialibrary.sync

import io.github.oshai.kotlinlogging.KotlinLogging
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Timer
import io.temporal.activity.ActivityExecutionContext
import io.temporal.activity.ActivityInfo
import io.temporal.client.ActivityCompletionException
import io.temporal.common.interceptors.ActivityInboundCallsInterceptor
import io.temporal.common.interceptors.ActivityInboundCallsInterceptorBase
import io.temporal.common.interceptors.WorkerInterceptorBase
import io.temporal.failure.ApplicationFailure
import org.springframework.stereotype.Component
import java.time.Instant

private val logger = KotlinLogging.logger {}

private enum class ActivityOutcome(val tag: String) {
    COMPLETED("completed"),
    CANCELLED("cancelled"),
    FAILED("failed"),
}

/** Computes the effective deadline for an activity attempt, respecting both start-to-close and schedule-to-close. */
internal fun ActivityInfo.effectiveDeadline(): Instant {
    val attemptDeadline = Instant.ofEpochMilli(startedTimestamp).plus(startToCloseTimeout)
    return if (scheduleToCloseTimeout.isZero) {
        attemptDeadline
    } else {
        val scheduledDeadline = Instant.ofEpochMilli(scheduledTimestamp).plus(scheduleToCloseTimeout)
        minOf(attemptDeadline, scheduledDeadline)
    }
}

/**
 * Temporal worker interceptor that applies bounded metrics, structured failure logging,
 * and sanitized [io.temporal.failure.ApplicationFailure] translation uniformly across all activities.
 */
@Component
class ActivityBoundaryInterceptor internal constructor(
    private val metrics: MeterRegistry,
    private val translator: ActivityFailureTranslator,
) : WorkerInterceptorBase() {
    override fun interceptActivity(next: ActivityInboundCallsInterceptor): ActivityInboundCallsInterceptor =
        object : ActivityInboundCallsInterceptorBase(next) {
            private lateinit var context: ActivityExecutionContext

            override fun init(context: ActivityExecutionContext) {
                this.context = context
                super.init(context)
            }

            override fun execute(
                input: ActivityInboundCallsInterceptor.ActivityInput,
            ): ActivityInboundCallsInterceptor.ActivityOutput {
                val info = context.info
                val sample = Timer.start(metrics)
                var outcome = ActivityOutcome.COMPLETED
                try {
                    return super.execute(input)
                } catch (cancelled: ActivityCompletionException) {
                    outcome = ActivityOutcome.CANCELLED
                    throw cancelled
                } catch (failure: ApplicationFailure) {
                    outcome = ActivityOutcome.FAILED
                    throw failure
                } catch (error: Exception) {
                    outcome = ActivityOutcome.FAILED
                    logger.atWarn {
                        message = "Activity failed"
                        payload =
                            mapOf(
                                "failureType" to error.javaClass.simpleName,
                                "workflowId" to info.workflowId,
                                "runId" to info.workflowRunId,
                                "activityId" to info.activityId,
                                "activityType" to info.activityType,
                                "attempt" to info.attempt,
                            )
                    }
                    throw translator.translate(error)
                } finally {
                    // Bounded tags only: entry/user/workflow identifiers belong in logs, never metric labels.
                    sample.stop(
                        Timer
                            .builder("media.library.activity")
                            .tag("activity", info.activityType)
                            .tag("outcome", outcome.tag)
                            .register(metrics),
                    )
                }
            }
        }
}
