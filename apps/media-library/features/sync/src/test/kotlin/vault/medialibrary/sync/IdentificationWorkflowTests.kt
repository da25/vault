package vault.medialibrary.sync

import io.temporal.activity.Activity
import io.temporal.client.WorkflowOptions
import io.temporal.client.WorkflowStub
import io.temporal.failure.ApplicationFailure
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
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

@Timeout(60)
internal class IdentificationWorkflowTests {
    @JvmField
    @RegisterExtension
    val temporal: TestWorkflowExtension =
        TestWorkflowExtension
            .newBuilder()
            .registerWorkflowImplementationTypes(IdentificationWorkflowImpl::class.java)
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
        val carried = SyncResult(identified = 5, unresolved = 2, failed = 3, skipped = 4)
        val result = workflow.identify(IdentificationBatch(scope, policy, summary = carried))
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
}
