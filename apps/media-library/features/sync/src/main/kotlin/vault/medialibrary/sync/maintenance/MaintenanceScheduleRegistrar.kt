package vault.medialibrary.sync.maintenance

import io.github.oshai.kotlinlogging.KotlinLogging
import io.grpc.Status
import io.temporal.api.enums.v1.ScheduleOverlapPolicy
import io.temporal.client.schedules.Schedule
import io.temporal.client.schedules.ScheduleActionStartWorkflow
import io.temporal.client.schedules.ScheduleAlreadyRunningException
import io.temporal.client.schedules.ScheduleClient
import io.temporal.client.schedules.ScheduleIntervalSpec
import io.temporal.client.schedules.ScheduleOptions
import io.temporal.client.schedules.SchedulePolicy
import io.temporal.client.schedules.ScheduleSpec
import io.temporal.client.schedules.ScheduleUpdate
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.scheduling.TaskScheduler
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.stereotype.Component
import vault.medialibrary.sync.temporal.SyncProperties
import vault.medialibrary.sync.temporal.scheduledWorkflowOptions
import java.time.Duration

private val EMPTY_SCHEDULE_OPTIONS: ScheduleOptions =
    ScheduleOptions.newBuilder().build()

private val SKIP_OVERLAP_SCHEDULE_POLICY: SchedulePolicy =
    SchedulePolicy
        .newBuilder()
        .setOverlap(ScheduleOverlapPolicy.SCHEDULE_OVERLAP_POLICY_SKIP)
        .build()

private val logger = KotlinLogging.logger {}

/** Registers and reconciles Temporal Schedules owned by the worker fleet. */
@Component
@EnableScheduling
@ConditionalOnProperty(name = ["spring.temporal.start-workers"], havingValue = "true", matchIfMissing = true)
internal class MaintenanceScheduleRegistrar(
    private val scheduleClient: ScheduleClient,
    private val scheduler: TaskScheduler,
    private val settings: SyncProperties,
) {
    @EventListener(ApplicationReadyEvent::class)
    fun ensureSchedules() {
        try {
            reconcile()
        } catch (error: RuntimeException) {
            val code = Status.fromThrowable(error).code
            when (code) {
                Status.Code.UNAVAILABLE, Status.Code.DEADLINE_EXCEEDED, Status.Code.RESOURCE_EXHAUSTED -> {
                    logger.warn { "Temporal maintenance schedules unavailable ($code). Retrying in one minute." }
                    scheduler.schedule(::ensureSchedules, scheduler.clock.instant().plusSeconds(60))
                }

                else -> throw error
            }
        }
    }

    private fun reconcile() {
        ensureSchedule(
            scheduleId = EXPIRED_AUTHORIZATIONS_SCHEDULE_ID,
            desired =
            schedule(
                workflowType = MaintenanceWorkflow::class.java,
                workflowId = EXPIRED_AUTHORIZATIONS_WORKFLOW_ID,
                interval = settings.cleanupInterval,
            ),
            interval = settings.cleanupInterval,
        )
        ensureSchedule(
            scheduleId = STALE_ENTRIES_SCHEDULE_ID,
            desired =
            schedule(
                workflowType = StaleEntryPurgeWorkflow::class.java,
                workflowId = STALE_ENTRIES_WORKFLOW_ID,
                interval = settings.staleEntryCleanupInterval,
            ),
            interval = settings.staleEntryCleanupInterval,
        )
    }

    private fun ensureSchedule(scheduleId: String, desired: Schedule, interval: Duration) {
        try {
            scheduleClient.createSchedule(
                scheduleId,
                desired,
                EMPTY_SCHEDULE_OPTIONS,
            )
        } catch (_: ScheduleAlreadyRunningException) {
            scheduleClient.getHandle(scheduleId).update { input ->
                ScheduleUpdate(
                    Schedule
                        .newBuilder(input.description.schedule)
                        .setAction(desired.action)
                        .setSpec(desired.spec)
                        .setPolicy(desired.policy)
                        .build(),
                )
            }
        }
        logger.atInfo {
            message = "Temporal maintenance schedule ensured"
            payload =
                mapOf(
                    "scheduleId" to scheduleId,
                    "interval" to interval.toString(),
                    "taskQueue" to settings.taskQueue,
                )
        }
    }

    private fun schedule(workflowType: Class<*>, workflowId: String, interval: Duration): Schedule = Schedule
        .newBuilder()
        .setAction(
            ScheduleActionStartWorkflow
                .newBuilder()
                .setWorkflowType(workflowType)
                .apply {
                    if (workflowType == StaleEntryPurgeWorkflow::class.java) {
                        setArguments(0)
                    }
                }.setOptions(scheduledWorkflowOptions(workflowId, settings.taskQueue))
                .build(),
        ).setSpec(
            ScheduleSpec
                .newBuilder()
                .setIntervals(listOf(ScheduleIntervalSpec(interval)))
                .setJitter(settings.cleanupJitter)
                .build(),
        ).setPolicy(SKIP_OVERLAP_SCHEDULE_POLICY)
        .build()
}
