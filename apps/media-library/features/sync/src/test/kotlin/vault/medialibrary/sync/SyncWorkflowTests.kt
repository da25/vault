package vault.medialibrary.sync

import io.temporal.activity.Activity
import io.temporal.client.WorkflowClient
import io.temporal.client.WorkflowFailedException
import io.temporal.client.WorkflowOptions
import io.temporal.client.WorkflowStub
import io.temporal.failure.ApplicationFailure
import io.temporal.failure.CanceledFailure
import io.temporal.testing.TestWorkflowEnvironment
import io.temporal.testing.TestWorkflowExtension
import io.temporal.testing.WorkflowReplayer
import io.temporal.worker.Worker
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.extension.RegisterExtension
import vault.medialibrary.identification.IDENTIFICATION_PROMPT_VERSION
import vault.medialibrary.identification.IdentificationCommand
import vault.medialibrary.identification.IdentificationOutcome
import vault.medialibrary.identification.IdentificationPolicy
import vault.medialibrary.inventory.ScanPolicy
import vault.medialibrary.inventory.ScanRequest
import vault.medialibrary.inventory.ScanScope
import vault.medialibrary.sync.activities.IdentificationActivities
import vault.medialibrary.sync.activities.InventoryActivities
import vault.medialibrary.sync.workflows.ConnectionScanWorkflowImpl
import vault.medialibrary.sync.workflows.ConnectionSyncCommand
import vault.medialibrary.sync.workflows.ConnectionSyncWorkflow
import vault.medialibrary.sync.workflows.ConnectionSyncWorkflowImpl
import vault.medialibrary.sync.workflows.IdentificationWorkflowImpl
import vault.medialibrary.sync.workflows.SyncPass
import vault.medialibrary.sync.workflows.connectionSyncWorkflowId
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.assertFailsWith

@Timeout(60)
internal class SyncWorkflowTests {
    @JvmField
    @RegisterExtension
    val temporal: TestWorkflowExtension =
        forcedReplayWorkflowExtension(
            ConnectionSyncWorkflowImpl::class.java,
            ConnectionScanWorkflowImpl::class.java,
            IdentificationWorkflowImpl::class.java,
        )

    @Test
    fun `connection sync runs scan then identification on configured queue and replays cleanly`(
        environment: TestWorkflowEnvironment,
        worker: Worker,
    ) {
        val fixture = Fixture()
        startWorker(environment, worker, fixture)
        val userId = UUID.randomUUID()
        val connId = UUID.randomUUID()
        val workflowId = connectionSyncWorkflowId(userId, connId)
        stub(environment, worker, workflowId).sync(command(userId, connId, worker.taskQueue))
        assertThat(fixture.scanned).containsExactly(connId)
        assertThat(fixture.epochs.get()).isEqualTo(1L)
        assertThat(fixture.closed).containsExactly(connId)
        assertThat(fixture.selected.map { it.request.connectionId }).containsExactly(connId)
        WorkflowReplayer.replayWorkflowExecution(
            environment.workflowClient.fetchHistory(workflowId),
            ConnectionSyncWorkflowImpl::class.java,
        )
    }

    @Test
    fun `signal-with-start coalesces multiple concurrent resync requests into exactly one follow-up pass`(
        environment: TestWorkflowEnvironment,
        worker: Worker,
    ) {
        val releaseFirstPass = CountDownLatch(1)
        val fixture = Fixture(gateFirstScan = releaseFirstPass)
        startWorker(environment, worker, fixture)
        val userId = UUID.randomUUID()
        val connId = UUID.randomUUID()
        val workflowId = connectionSyncWorkflowId(userId, connId)
        val cmd = command(userId, connId, worker.taskQueue)

        val wf = stub(environment, worker, workflowId)
        val batch = environment.workflowClient.newSignalWithStartRequest()
        batch.add(wf::sync, cmd)
        batch.add(wf::requestResync)
        val execution = environment.workflowClient.signalWithStart(batch)

        assertThat(fixture.entered.await(10, TimeUnit.SECONDS)).isTrue()
        // Send 5 rapid resync signals while pass #1 is running — all must coalesce into 1 follow-up pass.
        repeat(5) {
            val next = stub(environment, worker, workflowId)
            val signalBatch = environment.workflowClient.newSignalWithStartRequest()
            signalBatch.add(next::sync, cmd)
            signalBatch.add(next::requestResync)
            val signaled = environment.workflowClient.signalWithStart(signalBatch)
            assertThat(signaled.runId).isEqualTo(execution.runId)
        }
        releaseFirstPass.countDown()

        WorkflowStub.fromTyped(wf).getResult(20, TimeUnit.SECONDS, Any::class.java)
        assertThat(fixture.epochs.get()).isEqualTo(2L)
        assertThat(fixture.scanned).hasSize(2)
        assertThat(fixture.selected).hasSize(2)
        assertThat(fixture.selected.map { it.request.authorizationGeneration }).doesNotHaveDuplicates()
    }

    @Test
    fun `cancellation reaches child scan waits for cleanup and remains cancellation`(
        environment: TestWorkflowEnvironment,
        worker: Worker,
    ) {
        val fixture = Fixture(block = true)
        startWorker(environment, worker, fixture)
        val userId = UUID.randomUUID()
        val connId = UUID.randomUUID()
        val workflow = stub(environment, worker, connectionSyncWorkflowId(userId, connId))
        WorkflowClient.start(workflow::sync, command(userId, connId, worker.taskQueue))
        assertThat(fixture.entered.await(10, TimeUnit.SECONDS)).isTrue()
        val handle = WorkflowStub.fromTyped(workflow)
        handle.cancel()
        val error =
            assertFailsWith<WorkflowFailedException> { handle.getResult(20, TimeUnit.SECONDS, Void::class.java) }
        assertThat(error.cause).isInstanceOf(CanceledFailure::class.java)
        assertThat(fixture.active.get()).isEqualTo(0)
        assertThat(fixture.closed).containsExactly(connId)
    }

    @Test
    fun `failed scan propagates failure after closing scope`(environment: TestWorkflowEnvironment, worker: Worker) {
        val userId = UUID.randomUUID()
        val connId = UUID.randomUUID()
        val fixture = Fixture(failed = connId)
        startWorker(environment, worker, fixture)
        assertFailsWith<WorkflowFailedException> {
            stub(environment, worker, connectionSyncWorkflowId(userId, connId))
                .sync(command(userId, connId, worker.taskQueue))
        }
        assertThat(fixture.closed).containsExactly(connId)
        assertThat(fixture.selected).isEmpty()
    }

    @Test
    fun `pass totals compose and keep a recovered failure in the attempt counts`() {
        val first = SyncResult(failed = 1, removed = 2)
        val retry = SyncResult(identified = 1)
        val last = SyncResult(unresolved = 3, skipped = 1)
        assertThat(SyncResult() + first).isEqualTo(first)
        assertThat(first + SyncResult()).isEqualTo(first)
        assertThat((first + retry) + last).isEqualTo(first + (retry + last))
        assertThat(first + retry).isEqualTo(SyncResult(identified = 1, failed = 1, removed = 2))
    }

    class Fixture(
        val failed: UUID? = null,
        val block: Boolean = false,
        val gateFirstScan: CountDownLatch? = null,
    ) : InventoryActivities,
        IdentificationActivities {
        val selected = CopyOnWriteArrayList<ScanScope>()
        val epochs = AtomicLong()
        val scanned = CopyOnWriteArrayList<UUID>()
        val scopes = CopyOnWriteArrayList<ScanScope>()
        val closed = CopyOnWriteArrayList<UUID>()
        val active = AtomicInteger()
        val entered = CountDownLatch(1)

        override fun select(scope: ScanScope, after: UUID?, limit: Int, identificationVersion: Int): List<UUID> {
            assertThat(active.get()).isZero()
            assertThat(closed.size).isEqualTo(scanned.size)
            selected.add(scope)
            return emptyList()
        }

        override fun recordFailure(command: IdentificationCommand): IdentificationOutcome = IdentificationOutcome.FAILED

        override fun identify(command: IdentificationCommand): IdentificationOutcome = error("No entries")

        override fun preparePass(userId: UUID, connectionId: UUID): SyncPass {
            val policy =
                ScanPolicy(
                    1,
                    Duration.ofSeconds(30),
                    Duration.ofMinutes(2),
                    Duration.ofSeconds(1),
                    1,
                    Duration.ofMinutes(2),
                )
            return SyncPass(
                scope = ScanScope(
                    ScanRequest(userId, connectionId, UUID.randomUUID(), policy),
                    epochs.incrementAndGet(),
                ),
                identification =
                IdentificationPolicy(
                    "test",
                    IDENTIFICATION_PROMPT_VERSION,
                    100,
                    4,
                    16,
                    Duration.ofMinutes(10),
                    Duration.ofMinutes(30),
                    Duration.ofMinutes(2),
                    3,
                ),
            )
        }

        override fun initialize(scope: ScanScope) = Unit

        override fun close(scope: ScanScope) {
            closed.add(scope.request.connectionId)
        }

        override fun scan(scope: ScanScope): Long {
            scopes.add(scope)
            scanned.add(scope.request.connectionId)
            active.incrementAndGet()
            entered.countDown()
            try {
                if (scope.request.connectionId == failed) {
                    throw ApplicationFailure.newNonRetryableFailure("Synthetic failure", "InvalidSource")
                }
                if (scope.epoch == 1L && gateFirstScan != null) {
                    assertThat(gateFirstScan.await(10, TimeUnit.SECONDS)).isTrue()
                }
                if (block) {
                    while (true) {
                        Activity.getExecutionContext().heartbeat("synthetic-wait")
                        Thread.sleep(20)
                    }
                }
                Thread.sleep(50)
                return 0L
            } finally {
                active.decrementAndGet()
            }
        }
    }

    private fun command(userId: UUID, connectionId: UUID, identificationTaskQueue: String): ConnectionSyncCommand =
        ConnectionSyncCommand(userId, connectionId, identificationTaskQueue)

    private fun startWorker(environment: TestWorkflowEnvironment, worker: Worker, operations: InventoryActivities) {
        worker.registerActivitiesImplementations(operations)
        environment.start()
    }

    private fun stub(environment: TestWorkflowEnvironment, worker: Worker, id: String): ConnectionSyncWorkflow =
        environment.workflowClient.newWorkflowStub(
            ConnectionSyncWorkflow::class.java,
            WorkflowOptions
                .newBuilder()
                .setWorkflowId(id)
                .setTaskQueue(worker.taskQueue)
                .build(),
        )
}
