package vault.medialibrary.sync

import io.temporal.client.WorkflowOptions
import io.temporal.client.WorkflowStub
import io.temporal.testing.TemporalDevServerOptions
import io.temporal.testing.TestWorkflowEnvironment
import io.temporal.testing.WorkflowReplayer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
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

@Timeout(90)
internal class IdentificationContinuationTests {
    @Test
    fun `actual continuation preserves cursor and totals and every run replays`() {
        val server =
            TemporalDevServerOptions
                .newBuilder()
                .setExtraArgs("--dynamic-config-value", "limit.historyCount.suggestContinueAsNew=30")
                .build()
        TestWorkflowEnvironment.startLocal(server).use { environment ->
            val ids = (1L..12L).map { UUID(0, it) }
            val processed = CopyOnWriteArrayList<UUID>()
            val worker = environment.newWorker("identification-continuation")
            worker.registerWorkflowImplementationTypes(IdentificationWorkflowImpl::class.java)
            worker.registerActivitiesImplementations(
                object : IdentificationActivities {
                    override fun select(
                        scope: ScanScope,
                        after: UUID?,
                        limit: Int,
                        identificationVersion: Int,
                    ): List<UUID> = ids.filter { after == null || it > after }.take(limit)

                    override fun identify(command: IdentificationCommand): IdentificationOutcome {
                        processed.add(command.entryId)
                        return IdentificationOutcome.IDENTIFIED
                    }

                    override fun recordFailure(command: IdentificationCommand): IdentificationOutcome =
                        error("No synthetic failures")
                },
            )
            environment.start()
            val policy =
                IdentificationPolicy(
                    "synthetic",
                    IDENTIFICATION_PROMPT_VERSION,
                    1,
                    1,
                    16,
                    Duration.ofMinutes(10),
                    Duration.ofMinutes(30),
                    Duration.ofMinutes(2),
                    1,
                )
            val scope =
                ScanScope(
                    ScanRequest(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        ScanPolicy(
                            100,
                            Duration.ofMinutes(10),
                            Duration.ofMinutes(30),
                            Duration.ofSeconds(60),
                            1,
                            Duration.ofMinutes(2),
                        ),
                    ),
                    1,
                )
            val workflow =
                environment.workflowClient.newWorkflowStub(
                    IdentificationWorkflow::class.java,
                    WorkflowOptions
                        .newBuilder()
                        .setTaskQueue(worker.taskQueue)
                        .build(),
                )
            val result =
                workflow.identify(
                    IdentificationBatch(scope, policy, summary = SyncResult(unresolved = 2)),
                )
            assertThat(result).isEqualTo(SyncResult(identified = 12, unresolved = 2))
            assertThat(processed).containsExactlyElementsOf(ids)
            val execution = requireNotNull(WorkflowStub.fromTyped(workflow).execution)
            var runId = execution.runId
            var runs = 0
            while (true) {
                val history = environment.workflowClient.fetchHistory(execution.workflowId, runId)
                WorkflowReplayer.replayWorkflowExecution(history, IdentificationWorkflowImpl::class.java)
                runs++
                val closed =
                    history.history.eventsList
                        .last()
                if (!closed.hasWorkflowExecutionContinuedAsNewEventAttributes()) {
                    break
                }
                runId = closed.workflowExecutionContinuedAsNewEventAttributes.newExecutionRunId
            }
            assertThat(runs).isGreaterThan(1)
            assertThat(processed).containsExactlyElementsOf(ids)
        }
    }
}
