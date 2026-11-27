package vault.medialibrary.sync

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.temporal.activity.Activity
import io.temporal.client.WorkflowClient
import io.temporal.client.WorkflowFailedException
import io.temporal.client.WorkflowOptions
import io.temporal.client.WorkflowStub
import io.temporal.client.WorkflowTargetOptions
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
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import vault.medialibrary.identification.IDENTIFICATION_PROMPT_VERSION
import vault.medialibrary.identification.IdentificationCommand
import vault.medialibrary.identification.IdentificationOutcome
import vault.medialibrary.identification.IdentificationPolicy
import vault.medialibrary.inventory.ScanPolicy
import vault.medialibrary.inventory.ScanRequest
import vault.medialibrary.inventory.ScanScope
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
            SyncWorkflowImpl::class.java,
            ConnectionScanWorkflowImpl::class.java,
            IdentificationWorkflowImpl::class.java,
        )

    @Test
    fun `cancellation targets exactly the authenticated users pinned run`() {
        val client = mockk<WorkflowClient>()
        val handle = mockk<WorkflowStub>()
        val target = slot<WorkflowTargetOptions>()
        every { client.newUntypedWorkflowStub(capture(target)) } returns handle
        every { handle.cancel() } returns Unit
        val userId = UUID.randomUUID()
        val runId = UUID.randomUUID()
        SyncService(client, mockk(), mockk(), mockk(), mockk(), mockk()).cancel(userId, runId)
        assertThat(target.captured.workflowId).isEqualTo(syncWorkflowId(userId))
        assertThat(target.captured.runId).isEqualTo(runId.toString())
        verify(exactly = 1) { handle.cancel() }
    }

    @ParameterizedTest
    @ValueSource(ints = [1, 2, 4])
    fun `parent bounds parallel scans settles all selected children and replays`(
        concurrency: Int,
        environment: TestWorkflowEnvironment,
        worker: Worker,
    ) {
        val fixture = Fixture()
        startWorker(environment, worker, fixture)
        val id = "parent-${UUID.randomUUID()}"
        stub(environment, worker, id).sync(command(5, concurrency))
        assertThat(fixture.scanned.size).isEqualTo(5)
        assertThat(fixture.epochs.get()).isEqualTo(1L)
        assertThat(fixture.scopes.map { it.epoch }).containsOnly(1L)
        assertThat(fixture.closed.size).isEqualTo(5)
        assertThat(fixture.maximum.get() <= concurrency).isTrue()
        WorkflowReplayer.replayWorkflowExecution(
            environment.workflowClient.fetchHistory(id),
            SyncWorkflowImpl::class.java,
        )
        assertThat(fixture.scanned.size).isEqualTo(5)
    }

    @Test
    fun `failed child waits for its sibling to settle and does not launch the next window`(
        environment: TestWorkflowEnvironment,
        worker: Worker,
    ) {
        val request = command(3, concurrency = 2)
        val sorted = request.connections.sortedBy { it.connectionId }
        val fixture = Fixture(failed = sorted[0].connectionId)
        startWorker(environment, worker, fixture)
        assertFailsWith<WorkflowFailedException> { stub(environment, worker).sync(request) }
        assertThat(fixture.scanned.toSet()).isEqualTo(
            sorted
                .take(2)
                .map { it.connectionId }
                .toSet(),
        )
        assertThat(fixture.closed.size).isEqualTo(2)
        assertThat(fixture.active.get()).isEqualTo(0)
    }

    @Test
    fun `parent cancellation reaches children waits for cleanup and remains cancellation`(
        environment: TestWorkflowEnvironment,
        worker: Worker,
    ) {
        val fixture = Fixture(block = true)
        startWorker(environment, worker, fixture)
        val workflow = stub(environment, worker)
        WorkflowClient.start(workflow::sync, command(2, concurrency = 2))
        assertThat(fixture.entered.await(10, TimeUnit.SECONDS)).isTrue()
        val handle = WorkflowStub.fromTyped(workflow)
        handle.cancel()
        val error =
            assertFailsWith<WorkflowFailedException> { handle.getResult(20, TimeUnit.SECONDS, Void::class.java) }
        assertThat(error.cause).isInstanceOf(CanceledFailure::class.java)
        assertThat(fixture.active.get()).isEqualTo(0)
        assertThat(fixture.closed.size).isEqualTo(fixture.scanned.size)
    }

    @Test
    fun `identification begins only after every selected connection has completed and closed`(
        environment: TestWorkflowEnvironment,
        worker: Worker,
    ) {
        val fixture = Fixture(expectedConnections = 3)
        startWorker(environment, worker, fixture)
        val policy =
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
            )
        stub(environment, worker).sync(command(3, concurrency = 2).copy(identification = policy))
        assertThat(fixture.selected.size).isEqualTo(3)
        assertThat(
            fixture.selected
                .map { it.request.connectionId }
                .toSet(),
        ).isEqualTo(fixture.scanned.toSet())
    }

    class Fixture(
        val failed: UUID? = null,
        val block: Boolean = false,
        val expectedConnections: Int? = null,
    ) : InventoryOperations,
        IdentificationOperations {
        val selected = CopyOnWriteArrayList<ScanScope>()

        override fun select(scope: ScanScope, after: UUID?, limit: Int): List<UUID> {
            assertThat(active.get()).isZero()
            assertThat(closed.size).isEqualTo(scanned.size)
            expectedConnections?.let { assertThat(scanned.size).isEqualTo(it) }
            selected.add(scope)
            return emptyList()
        }

        override fun recordFailure(command: IdentificationCommand): IdentificationOutcome = IdentificationOutcome.FAILED

        override fun identify(command: IdentificationCommand): IdentificationOutcome = error("No entries")

        val epochs = AtomicLong()
        val scanned = CopyOnWriteArrayList<UUID>()
        val scopes = CopyOnWriteArrayList<ScanScope>()
        val closed = CopyOnWriteArrayList<UUID>()
        val active = AtomicInteger()
        val maximum = AtomicInteger()
        val entered = CountDownLatch(2)

        override fun allocateEpoch(): Long = epochs.incrementAndGet()

        override fun initialize(scope: ScanScope) = Unit

        override fun close(scope: ScanScope) {
            closed.add(scope.request.connectionId)
        }

        override fun scan(scope: ScanScope): Long {
            scopes.add(scope)
            scanned.add(scope.request.connectionId)
            maximum.accumulateAndGet(active.incrementAndGet(), ::maxOf)
            entered.countDown()
            try {
                if (scope.request.connectionId ==
                    failed
                ) {
                    throw ApplicationFailure.newNonRetryableFailure("Synthetic failure", "InvalidSource")
                }
                if (block) {
                    while (true) {
                        Activity.getExecutionContext().heartbeat("synthetic-wait")
                        Thread.sleep(20)
                    }
                }
                Thread.sleep(100)
                return 0L
            } finally {
                active.decrementAndGet()
            }
        }
    }

    private fun command(count: Int, concurrency: Int): SyncCommand {
        val userId = UUID.randomUUID()
        val policy =
            ScanPolicy(
                1,
                Duration.ofSeconds(30),
                Duration.ofMinutes(2),
                Duration.ofSeconds(1),
                1,
                Duration.ofMinutes(2),
            )
        return SyncCommand(
            List(count) {
                ScanRequest(userId, UUID.randomUUID(), UUID.randomUUID(), policy)
            },
            concurrency,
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

    private fun startWorker(environment: TestWorkflowEnvironment, worker: Worker, operations: InventoryOperations) {
        worker.registerActivitiesImplementations(operations)
        environment.start()
    }

    private fun stub(
        environment: TestWorkflowEnvironment,
        worker: Worker,
        id: String = "parent-${UUID.randomUUID()}",
    ): SyncWorkflow = environment.workflowClient.newWorkflowStub(
        SyncWorkflow::class.java,
        WorkflowOptions
            .newBuilder()
            .setWorkflowId(id)
            .setTaskQueue(worker.taskQueue)
            .build(),
    )
}
