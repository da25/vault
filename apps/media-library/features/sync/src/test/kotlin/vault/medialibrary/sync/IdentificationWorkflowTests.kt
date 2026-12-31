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
import io.temporal.worker.WorkerOptions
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
import vault.medialibrary.sync.workflows.IdentificationBatch
import vault.medialibrary.sync.workflows.IdentificationWorkflow
import vault.medialibrary.sync.workflows.IdentificationWorkflowImpl
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertFailsWith

@Timeout(60)
internal class IdentificationWorkflowTests {
    @JvmField
    @RegisterExtension
    val temporal: TestWorkflowExtension =
        TestWorkflowExtension
            .newBuilder()
            .setWorkerOptions(
                WorkerOptions.newBuilder().setMaxHeartbeatThrottleInterval(Duration.ofMillis(100)).build(),
            ).registerWorkflowImplementationTypes(IdentificationWorkflowImpl::class.java)
            .setDoNotStart(true)
            .build()

    @Test
    fun `retry restarts one entry failure does not stop others and cursor skips failed entries`(
        environment: TestWorkflowEnvironment,
        worker: Worker,
    ) {
        val ids = (1L..4L).map { UUID(0, it) }
        val attempts = CopyOnWriteArrayList<Pair<UUID, Int>>()
        worker.registerActivitiesImplementations(
            object : IdentificationActivities {
                override fun select(
                    scope: ScanScope,
                    after: UUID?,
                    limit: Int,
                    identificationVersion: Int,
                ): List<UUID> = ids.filter { after == null || it > after }.take(limit)

                override fun recordFailure(command: IdentificationCommand): IdentificationOutcome =
                    IdentificationOutcome.FAILED

                override fun identify(command: IdentificationCommand): IdentificationOutcome {
                    val attempt =
                        Activity
                            .getExecutionContext()
                            .info.attempt
                    attempts.add(command.entryId to attempt)
                    if (command.entryId == ids[0] &&
                        attempt == 1
                    ) {
                        throw ApplicationFailure.newFailure("temporary", "Temporary")
                    }
                    if (command.entryId == ids[1]) {
                        throw ApplicationFailure.newNonRetryableFailure("unusable", "Rejected")
                    }
                    return IdentificationOutcome.IDENTIFIED
                }
            },
        )
        environment.start()
        val (workflow, batch) = setup(environment, worker)
        val carried = SyncResult(identified = 5, unresolved = 2, failed = 3, skipped = 4)
        val result = workflow.identify(batch.copy(summary = carried))
        assertThat(result).isEqualTo(SyncResult(identified = 8, unresolved = 2, failed = 4, skipped = 4))
        assertThat(attempts.count { it.first == ids[0] }).isEqualTo(2)
        assertThat(attempts.count { it.first == ids[1] }).isEqualTo(1)
        assertThat(attempts.map { it.first }).containsAll(ids)
        WorkflowReplayer.replayWorkflowExecution(
            environment.workflowClient.fetchHistory(
                requireNotNull(WorkflowStub.fromTyped(workflow).execution).workflowId,
            ),
            IdentificationWorkflowImpl::class.java,
        )
        assertThat(attempts.size).isEqualTo(5)
    }

    @Test
    fun `cancel drains concurrent identifications without recording item failures`(
        environment: TestWorkflowEnvironment,
        worker: Worker,
    ) {
        val started = CountDownLatch(2)
        val stopped = CountDownLatch(2)
        val failures = CopyOnWriteArrayList<UUID>()
        worker.registerActivitiesImplementations(
            object : IdentificationActivities {
                override fun select(
                    scope: ScanScope,
                    after: UUID?,
                    limit: Int,
                    identificationVersion: Int,
                ): List<UUID> = listOf(UUID(0, 1), UUID(0, 2))

                override fun recordFailure(command: IdentificationCommand): IdentificationOutcome {
                    failures.add(command.entryId)
                    return IdentificationOutcome.FAILED
                }

                override fun identify(command: IdentificationCommand): IdentificationOutcome {
                    started.countDown()
                    try {
                        while (true) {
                            Activity.getExecutionContext().heartbeat("identifying")
                            Thread.sleep(50)
                        }
                    } finally {
                        stopped.countDown()
                    }
                }
            },
        )
        environment.start()
        val (workflow, batch) = setup(environment, worker)
        WorkflowClient.start(workflow::identify, batch)
        assertThat(started.await(10, TimeUnit.SECONDS)).isTrue()
        val handle = WorkflowStub.fromTyped(workflow)
        handle.cancel()
        val error =
            assertFailsWith<WorkflowFailedException> { handle.getResult(20, TimeUnit.SECONDS, Void::class.java) }
        assertThat(error.cause).isInstanceOf(CanceledFailure::class.java)
        assertThat(stopped.count).isZero()
        assertThat(failures).isEmpty()
    }

    private fun setup(
        environment: TestWorkflowEnvironment,
        worker: Worker,
    ): Pair<IdentificationWorkflow, IdentificationBatch> {
        val policy =
            IdentificationPolicy(
                "test-model",
                IDENTIFICATION_PROMPT_VERSION,
                2,
                2,
                16,
                Duration.ofMinutes(10),
                Duration.ofMinutes(30),
                Duration.ofMinutes(2),
                3,
            )
        val scanPolicy =
            ScanPolicy(
                100,
                Duration.ofMinutes(10),
                Duration.ofMinutes(30),
                Duration.ofSeconds(60),
                3,
                Duration.ofMinutes(2),
            )
        val scope = ScanScope(ScanRequest(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), scanPolicy), 1)
        val workflow =
            environment.workflowClient.newWorkflowStub(
                IdentificationWorkflow::class.java,
                WorkflowOptions
                    .newBuilder()
                    .setTaskQueue(worker.taskQueue)
                    .build(),
            )
        return workflow to IdentificationBatch(scope, policy)
    }
}
