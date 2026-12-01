package vault.medialibrary.sync

import io.github.oshai.kotlinlogging.KotlinLogging
import io.temporal.client.schedules.Schedule
import io.temporal.client.schedules.ScheduleActionStartWorkflow
import io.temporal.client.schedules.ScheduleAlreadyRunningException
import io.temporal.client.schedules.ScheduleClient
import io.temporal.client.schedules.ScheduleIntervalSpec
import io.temporal.client.schedules.ScheduleSpec
import io.temporal.client.schedules.ScheduleUpdate
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component
import java.time.Duration

private val logger = KotlinLogging.logger {}

/** Registers and reconciles Temporal Schedules owned by the worker fleet. */
@Component
@ConditionalOnProperty(name = ["spring.temporal.start-workers"], matchIfMissing = true)
internal class MaintenanceScheduleRegistrar(
    private val scheduleClient: ScheduleClient,
    private val settings: SyncSettings,
) {
    @EventListener(ApplicationReadyEvent::class)
    fun ensureSchedules() {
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
                .setOptions(scheduledWorkflowOptions(workflowId, settings.taskQueue))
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
