package vault.medialibrary.sync

import io.github.oshai.kotlinlogging.KotlinLogging
import io.temporal.api.enums.v1.ScheduleOverlapPolicy
import io.temporal.client.WorkflowOptions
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
import org.springframework.stereotype.Component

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
        val desired = expiredAuthorizationsSchedule()
        try {
            scheduleClient.createSchedule(
                EXPIRED_AUTHORIZATIONS_SCHEDULE_ID,
                desired,
                ScheduleOptions.newBuilder().build(),
            )
        } catch (_: ScheduleAlreadyRunningException) {
            scheduleClient.getHandle(EXPIRED_AUTHORIZATIONS_SCHEDULE_ID).update { input ->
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
                    "scheduleId" to EXPIRED_AUTHORIZATIONS_SCHEDULE_ID,
                    "interval" to settings.cleanupInterval.toString(),
                    "taskQueue" to settings.taskQueue,
                )
        }
    }

    private fun expiredAuthorizationsSchedule(): Schedule = Schedule
        .newBuilder()
        .setAction(
            ScheduleActionStartWorkflow
                .newBuilder()
                .setWorkflowType(MaintenanceWorkflow::class.java)
                .setOptions(
                    WorkflowOptions
                        .newBuilder()
                        .setWorkflowId(EXPIRED_AUTHORIZATIONS_WORKFLOW_ID)
                        .setTaskQueue(settings.taskQueue)
                        .build(),
                ).build(),
        ).setSpec(
            ScheduleSpec
                .newBuilder()
                .setIntervals(listOf(ScheduleIntervalSpec(settings.cleanupInterval)))
                .setJitter(settings.cleanupJitter)
                .build(),
        ).setPolicy(
            SchedulePolicy
                .newBuilder()
                .setOverlap(ScheduleOverlapPolicy.SCHEDULE_OVERLAP_POLICY_SKIP)
                .build(),
        ).build()
}
