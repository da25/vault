package vault.medialibrary.sync

import io.temporal.activity.Activity
import io.temporal.api.enums.v1.RetryState
import io.temporal.client.WorkflowClient
import io.temporal.client.WorkflowFailedException
import io.temporal.client.WorkflowOptions
import io.temporal.client.WorkflowStub
import io.temporal.failure.ActivityFailure
import io.temporal.failure.ApplicationFailure
import io.temporal.failure.CanceledFailure
import io.temporal.testing.TestWorkflowEnvironment
import io.temporal.testing.TestWorkflowExtension
import io.temporal.worker.Worker
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.extension.RegisterExtension
import vault.medialibrary.inventory.ScanPolicy
import vault.medialibrary.inventory.ScanRequest
import vault.medialibrary.inventory.ScanScope
import vault.medialibrary.sync.activities.InventoryActivities
import vault.medialibrary.sync.workflows.ConnectionScanWorkflow
import vault.medialibrary.sync.workflows.ConnectionScanWorkflowImpl
import vault.medialibrary.sync.workflows.SyncPass
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

@Timeout(30)
internal class ScanCleanupTests {
    @JvmField
    @RegisterExtension
    val temporal: TestWorkflowExtension =
        TestWorkflowExtension
            .newBuilder()
            .registerWorkflowImplementationTypes(ConnectionScanWorkflowImpl::class.java)
            .setDoNotStart(true)
            .build()

    @Test
    fun `temporary cleanup failure retries successfully`(environment: TestWorkflowEnvironment, worker: Worker) {
        val fixture = CleanupFixture(failuresBeforeClose = 1)
        val workflow = start(environment, worker, fixture)
        workflow.scan(ScanScope(request(), 1))
        assertThat(fixture.closes.get()).isEqualTo(2)
    }

    @Test
    fun `cleanup exhaustion fails a successful scan within its total budget`(
        environment: TestWorkflowEnvironment,
        worker: Worker,
    ) {
        val fixture = CleanupFixture()
        val workflow = start(environment, worker, fixture)
        val error = assertFailsWith<WorkflowFailedException> { workflow.scan(ScanScope(request(), 1)) }
        val activity = assertIs<ActivityFailure>(error.cause)
        assertThat(activity.activityType).isEqualTo("Close")
        assertThat(activity.retryState).isEqualTo(RetryState.RETRY_STATE_TIMEOUT)
        assertThat(assertIs<ApplicationFailure>(activity.cause).type).isEqualTo("DatabaseUnavailable")
        assertThat(fixture.closes.get() > 1).isTrue()
        val execution = requireNotNull(WorkflowStub.fromTyped(workflow).execution)
        val close =
            environment.workflowClient
                .fetchHistory(execution.workflowId)
                .history.eventsList
                .single {
                    it.hasActivityTaskScheduledEventAttributes() &&
                        it.activityTaskScheduledEventAttributes.activityType.name == "Close"
                }
        assertThat(close.activityTaskScheduledEventAttributes.scheduleToCloseTimeout.seconds).isEqualTo(45L)
    }

    @Test
    fun `cleanup exhaustion preserves the original scan failure`(environment: TestWorkflowEnvironment, worker: Worker) {
        val workflow = start(environment, worker, CleanupFixture(failScan = true))
        val error = assertFailsWith<WorkflowFailedException> { workflow.scan(ScanScope(request(), 1)) }
        val activity = assertIs<ActivityFailure>(error.cause)
        assertThat(activity.activityType).isEqualTo("Scan")
        assertThat(assertIs<ApplicationFailure>(activity.cause).type).isEqualTo("SourceRejected")
    }

    @Test
    fun `cleanup exhaustion preserves cancellation`(environment: TestWorkflowEnvironment, worker: Worker) {
        val fixture = CleanupFixture(blockScan = true)
        val workflow = start(environment, worker, fixture)
        WorkflowClient.start(workflow::scan, ScanScope(request(), 1))
        assertThat(fixture.entered.await(10, TimeUnit.SECONDS)).isTrue()
        val handle = WorkflowStub.fromTyped(workflow)
        handle.cancel()
        val error = assertFailsWith<WorkflowFailedException> { handle.getResult(Void::class.java) }
        assertIs<CanceledFailure>(error.cause)
        assertThat(fixture.closes.get() > 1).isTrue()
    }

    class CleanupFixture(
        val failuresBeforeClose: Int = Int.MAX_VALUE,
        val failScan: Boolean = false,
        val blockScan: Boolean = false,
    ) : InventoryActivities {
        val closes = AtomicInteger()
        val entered = CountDownLatch(1)

        override fun preparePass(userId: UUID, connectionId: UUID): SyncPass =
            error("Scan child does not prepare passes")

        override fun initialize(scope: ScanScope) = Unit

        override fun scan(scope: ScanScope): Long {
            if (failScan) {
                throw ApplicationFailure.newNonRetryableFailure("Synthetic rejection", "SourceRejected")
            }
            entered.countDown()
            while (blockScan) {
                Activity.getExecutionContext().heartbeat("waiting-for-cancellation")
                Thread.sleep(20)
            }
            return 0L
        }

        override fun close(scope: ScanScope) {
            if (closes.incrementAndGet() <= failuresBeforeClose) {
                throw ApplicationFailure.newFailure("Synthetic database outage", "DatabaseUnavailable")
            }
        }
    }

    private fun start(
        environment: TestWorkflowEnvironment,
        worker: Worker,
        fixture: CleanupFixture,
    ): ConnectionScanWorkflow {
        worker.registerActivitiesImplementations(fixture)
        environment.start()
        return environment.workflowClient.newWorkflowStub(
            ConnectionScanWorkflow::class.java,
            WorkflowOptions
                .newBuilder()
                .setTaskQueue(worker.taskQueue)
                .build(),
        )
    }

    private fun request() = ScanRequest(
        UUID.randomUUID(),
        UUID.randomUUID(),
        UUID.randomUUID(),
        ScanPolicy(
            pageSize = 100,
            attemptTimeout = Duration.ofSeconds(30),
            totalTimeout = Duration.ofMinutes(2),
            heartbeatTimeout = Duration.ofSeconds(1),
            maxAttempts = 1,
            cleanupTimeout = Duration.ofSeconds(45),
        ),
    )
}
