package vault.medialibrary.sync

import io.grpc.Status
import io.grpc.StatusRuntimeException
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.temporal.api.enums.v1.ScheduleOverlapPolicy
import io.temporal.client.WorkflowOptions
import io.temporal.client.schedules.Schedule
import io.temporal.client.schedules.ScheduleActionStartWorkflow
import io.temporal.client.schedules.ScheduleAlreadyRunningException
import io.temporal.client.schedules.ScheduleClient
import io.temporal.client.schedules.ScheduleDescription
import io.temporal.client.schedules.ScheduleHandle
import io.temporal.client.schedules.ScheduleIntervalSpec
import io.temporal.client.schedules.ScheduleOptions
import io.temporal.client.schedules.SchedulePolicy
import io.temporal.client.schedules.ScheduleSpec
import io.temporal.client.schedules.ScheduleState
import io.temporal.client.schedules.ScheduleUpdate
import io.temporal.client.schedules.ScheduleUpdateInput
import io.temporal.testing.TestWorkflowEnvironment
import io.temporal.testing.TestWorkflowExtension
import io.temporal.testing.WorkflowReplayer
import io.temporal.worker.Worker
import io.temporal.workflow.Functions
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.extension.RegisterExtension
import org.springframework.scheduling.TaskScheduler
import vault.medialibrary.sync.maintenance.EXPIRED_AUTHORIZATIONS_SCHEDULE_ID
import vault.medialibrary.sync.maintenance.EXPIRED_AUTHORIZATIONS_WORKFLOW_ID
import vault.medialibrary.sync.maintenance.MaintenanceActivities
import vault.medialibrary.sync.maintenance.MaintenanceScheduleRegistrar
import vault.medialibrary.sync.maintenance.MaintenanceWorkflow
import vault.medialibrary.sync.maintenance.MaintenanceWorkflowImpl
import vault.medialibrary.sync.maintenance.STALE_ENTRIES_SCHEDULE_ID
import vault.medialibrary.sync.temporal.SyncProperties
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertFailsWith

@Timeout(60)
internal class MaintenanceScheduleTests {
    @JvmField
    @RegisterExtension
    val temporal: TestWorkflowExtension = forcedReplayWorkflowExtension(MaintenanceWorkflowImpl::class.java)

    @Test
    fun `maintenance workflow runs purge activity and replays cleanly`(
        environment: TestWorkflowEnvironment,
        worker: Worker,
    ) {
        val calls = AtomicInteger()
        worker.registerActivitiesImplementations(
            object : MaintenanceActivities {
                override fun purgeExpiredAuthorizations(): Int {
                    calls.incrementAndGet()
                    return 3
                }

                override fun purgeStaleEntries(batchSize: Int): Int = 0
            },
        )
        environment.start()

        val id = "maintenance-${UUID.randomUUID()}"
        val stub =
            environment.workflowClient.newWorkflowStub(
                MaintenanceWorkflow::class.java,
                WorkflowOptions
                    .newBuilder()
                    .setWorkflowId(id)
                    .setTaskQueue(worker.taskQueue)
                    .build(),
            )
        assertThat(stub.purgeExpiredAuthorizations()).isEqualTo(3)
        assertThat(calls.get()).isEqualTo(1)

        WorkflowReplayer.replayWorkflowExecution(
            environment.workflowClient.fetchHistory(id),
            MaintenanceWorkflowImpl::class.java,
        )
    }

    @Test
    fun `schedule reconciliation retries a temporary outage but surfaces an invalid grant`() {
        val scheduler = mockk<TaskScheduler>()
        val client = mockk<ScheduleClient>()
        val retry = slot<Runnable>()
        every { scheduler.clock } returns Clock.fixed(Instant.EPOCH, Clock.systemUTC().zone)
        every { scheduler.schedule(capture(retry), Instant.EPOCH.plusSeconds(60)) } returns mockk()
        every { client.createSchedule(any(), any(), any<ScheduleOptions>()) } throws
            Status.UNAVAILABLE.asRuntimeException() andThen mockk<ScheduleHandle>()
        val registrar = MaintenanceScheduleRegistrar(client, scheduler, SyncProperties(taskQueue = "inventory"))
        registrar.ensureSchedules()
        retry.captured.run()
        verify(exactly = 3) { client.createSchedule(any(), any(), any<ScheduleOptions>()) }

        every { client.createSchedule(any(), any(), any<ScheduleOptions>()) } throws
            Status.PERMISSION_DENIED.asRuntimeException()
        assertFailsWith<StatusRuntimeException> { registrar.ensureSchedules() }
        verify(exactly = 1) { scheduler.schedule(any<Runnable>(), any<Instant>()) }
    }

    @Test
    fun `registrar creates non-overlapping Temporal schedule with configured interval`() {
        val scheduleClient = mockk<ScheduleClient>()
        val created = slot<Schedule>()
        every {
            scheduleClient.createSchedule(
                EXPIRED_AUTHORIZATIONS_SCHEDULE_ID,
                capture(created),
                any<ScheduleOptions>(),
            )
        } returns mockk<ScheduleHandle>()
        every {
            scheduleClient.createSchedule(
                STALE_ENTRIES_SCHEDULE_ID,
                any<Schedule>(),
                any<ScheduleOptions>(),
            )
        } returns mockk<ScheduleHandle>()

        val registrar =
            MaintenanceScheduleRegistrar(
                scheduleClient = scheduleClient,
                scheduler = mockk(),
                settings = SyncProperties(
                    taskQueue = "inventory",
                    cleanupInterval = Duration.ofMinutes(5),
                ),
            )
        registrar.ensureSchedules()

        val schedule = created.captured
        assertThat(schedule.policy?.overlap).isEqualTo(ScheduleOverlapPolicy.SCHEDULE_OVERLAP_POLICY_SKIP)
        assertThat(schedule.spec.intervals).containsExactly(ScheduleIntervalSpec(Duration.ofMinutes(5)))
        assertThat(schedule.spec.jitter).isEqualTo(Duration.ofSeconds(15))

        val action = schedule.action as ScheduleActionStartWorkflow
        assertThat(action.options.workflowId).isEqualTo(EXPIRED_AUTHORIZATIONS_WORKFLOW_ID)
        assertThat(action.options.taskQueue).isEqualTo("inventory")
    }

    @Test
    fun `registrar reconciles existing schedule while preserving operator pause state`() {
        val scheduleClient = mockk<ScheduleClient>()
        val handle = mockk<ScheduleHandle>()
        val updater = slot<Functions.Func1<ScheduleUpdateInput, ScheduleUpdate>>()

        every {
            scheduleClient.createSchedule(
                EXPIRED_AUTHORIZATIONS_SCHEDULE_ID,
                any(),
                any(),
            )
        } throws ScheduleAlreadyRunningException(RuntimeException("already exists"))
        every {
            scheduleClient.createSchedule(
                STALE_ENTRIES_SCHEDULE_ID,
                any(),
                any(),
            )
        } returns mockk<ScheduleHandle>()
        every { scheduleClient.getHandle(EXPIRED_AUTHORIZATIONS_SCHEDULE_ID) } returns handle
        every { handle.update(capture(updater)) } returns Unit

        val registrar =
            MaintenanceScheduleRegistrar(
                scheduleClient = scheduleClient,
                scheduler = mockk(),
                settings = SyncProperties(
                    taskQueue = "inventory",
                    cleanupInterval = Duration.ofMinutes(10),
                ),
            )
        registrar.ensureSchedules()

        verify(exactly = 1) { handle.update(any()) }
        val existingState = ScheduleState
            .newBuilder()
            .setPaused(true)
            .setNote("operator maintenance")
            .build()
        val existingSchedule =
            Schedule
                .newBuilder()
                .setAction(
                    ScheduleActionStartWorkflow
                        .newBuilder()
                        .setWorkflowType(MaintenanceWorkflow::class.java)
                        .setOptions(
                            WorkflowOptions
                                .newBuilder()
                                .setWorkflowId(EXPIRED_AUTHORIZATIONS_WORKFLOW_ID)
                                .setTaskQueue("inventory")
                                .build(),
                        ).build(),
                ).setSpec(
                    ScheduleSpec.newBuilder().setIntervals(listOf(ScheduleIntervalSpec(Duration.ofMinutes(5)))).build(),
                ).setPolicy(
                    SchedulePolicy
                        .newBuilder()
                        .setOverlap(
                            ScheduleOverlapPolicy.SCHEDULE_OVERLAP_POLICY_ALLOW_ALL,
                        ).build(),
                ).setState(existingState)
                .build()
        val description = mockk<ScheduleDescription>()
        every { description.schedule } returns existingSchedule

        val updated = updater.captured.apply(ScheduleUpdateInput(description)).schedule
        assertThat(updated.spec.intervals).containsExactly(ScheduleIntervalSpec(Duration.ofMinutes(10)))
        assertThat(updated.policy?.overlap).isEqualTo(ScheduleOverlapPolicy.SCHEDULE_OVERLAP_POLICY_SKIP)
        assertThat(updated.state?.isPaused).isTrue()
        assertThat(updated.state?.note).isEqualTo("operator maintenance")
    }
}
