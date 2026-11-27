package vault.medialibrary.sync

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonProperty
import io.temporal.activity.ActivityCancellationType
import io.temporal.activity.ActivityOptions
import io.temporal.common.RetryOptions
import io.temporal.failure.ActivityFailure
import io.temporal.failure.CanceledFailure
import io.temporal.workflow.Async
import io.temporal.workflow.Promise
import io.temporal.workflow.Workflow
import io.temporal.workflow.WorkflowInterface
import io.temporal.workflow.WorkflowMethod
import vault.medialibrary.identification.IdentificationCommand
import vault.medialibrary.identification.IdentificationOutcome
import vault.medialibrary.identification.IdentificationPolicy
import vault.medialibrary.identification.IdentificationSummary
import vault.medialibrary.inventory.ScanScope
import java.time.Duration
import java.util.UUID

data class IdentificationBatch
@JsonCreator
constructor(
    @param:JsonProperty("scope")
    val scope: ScanScope,
    @param:JsonProperty("policy")
    val policy: IdentificationPolicy,
    @param:JsonProperty("after")
    val after: UUID? = null,
    @param:JsonProperty("summary")
    val summary: IdentificationSummary = IdentificationSummary(),
)

@WorkflowInterface
interface IdentificationWorkflow {
    @WorkflowMethod
    fun identify(batch: IdentificationBatch): IdentificationSummary
}

private data class InFlightIdentification(
    val entryId: UUID,
    val result: Promise<IdentificationOutcome>,
)

private sealed interface Settlement {
    val summary: IdentificationSummary

    data class Recorded(override val summary: IdentificationSummary) : Settlement

    data class Canceled(
        override val summary: IdentificationSummary,
        val failure: CanceledFailure,
    ) : Settlement
}

class IdentificationWorkflowImpl : IdentificationWorkflow {
    override fun identify(batch: IdentificationBatch): IdentificationSummary {
        val policy = batch.policy
        val selection =
            Workflow.newActivityStub(
                IdentificationOperations::class.java,
                ActivityOptions
                    .newBuilder()
                    .setStartToCloseTimeout(Duration.ofSeconds(30))
                    .setRetryOptions(
                        RetryOptions
                            .newBuilder()
                            .setMaximumAttempts(5)
                            .build(),
                    ).build(),
            )
        val operations =
            Workflow.newActivityStub(
                IdentificationOperations::class.java,
                ActivityOptions
                    .newBuilder()
                    .setStartToCloseTimeout(policy.attemptTimeout)
                    .setScheduleToCloseTimeout(policy.totalTimeout)
                    .setHeartbeatTimeout(policy.heartbeatTimeout)
                    .setCancellationType(ActivityCancellationType.WAIT_CANCELLATION_COMPLETED)
                    .setRetryOptions(
                        RetryOptions
                            .newBuilder()
                            .setMaximumAttempts(policy.maxAttempts)
                            .build(),
                    ).build(),
            )
        var after = batch.after
        var summary = batch.summary
        while (true) {
            val entries = selection.select(batch.scope, after, policy.batchSize)
            if (entries.isEmpty()) {
                return summary
            }
            summary = processBatch(entries, batch, operations, selection, summary)
            after = entries.last()
            if (Workflow.getInfo().isContinueAsNewSuggested) {
                Workflow.continueAsNew(batch.copy(after = after, summary = summary))
            }
        }
    }

    // Rolling sliding window: keep up to policy.concurrency activities in flight and refill a slot
    // as soon as any activity finishes, avoiding head-of-line blocking on slow identifications.
    private fun processBatch(
        entries: List<UUID>,
        batch: IdentificationBatch,
        operations: IdentificationOperations,
        selection: IdentificationOperations,
        initialSummary: IdentificationSummary,
    ): IdentificationSummary {
        val remaining = ArrayDeque(entries)
        val inFlight = mutableListOf<InFlightIdentification>()
        var summary = initialSummary
        var cancellation: CanceledFailure? = null

        while (inFlight.isNotEmpty() || (cancellation == null && remaining.isNotEmpty())) {
            while (cancellation == null && inFlight.size < batch.policy.concurrency && remaining.isNotEmpty()) {
                val id = remaining.removeFirst()
                val promise = Async.function(operations::identify, IdentificationCommand(batch.scope, id, batch.policy))
                inFlight.add(InFlightIdentification(id, promise))
            }
            if (inFlight.isEmpty()) {
                break
            }
            try {
                Workflow.await { inFlight.any { it.result.isCompleted } }
            } catch (failure: CanceledFailure) {
                cancellation = failure
                for (task in inFlight) {
                    when (val settled = settle(task, batch, selection, summary)) {
                        is Settlement.Recorded -> {
                            summary = settled.summary
                        }

                        is Settlement.Canceled -> {
                            summary = settled.summary
                            cancellation = settled.failure
                        }
                    }
                }
                inFlight.clear()
                break
            }
            val completed = inFlight.filter { it.result.isCompleted }
            inFlight.removeAll(completed)
            for (task in completed) {
                when (val settled = settle(task, batch, selection, summary)) {
                    is Settlement.Recorded -> {
                        summary = settled.summary
                    }

                    is Settlement.Canceled -> {
                        summary = settled.summary
                        cancellation = settled.failure
                    }
                }
            }
        }
        cancellation?.let { throw it }
        return summary
    }

    private fun settle(
        task: InFlightIdentification,
        batch: IdentificationBatch,
        selection: IdentificationOperations,
        summary: IdentificationSummary,
    ): Settlement = try {
        Settlement.Recorded(summary.record(task.result.get()))
    } catch (failure: ActivityFailure) {
        if (failure.cause is CanceledFailure) {
            Settlement.Canceled(summary, failure.cause as CanceledFailure)
        } else {
            val command = IdentificationCommand(batch.scope, task.entryId, batch.policy)
            Settlement.Recorded(summary.record(selection.recordFailure(command)))
        }
    } catch (failure: CanceledFailure) {
        Settlement.Canceled(summary, failure)
    }
}
