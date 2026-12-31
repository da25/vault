package vault.medialibrary.sync.workflows

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonProperty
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
import vault.medialibrary.inventory.ScanScope
import vault.medialibrary.sync.SyncResult
import vault.medialibrary.sync.activities.IdentificationActivities
import vault.medialibrary.sync.temporal.IDENTIFICATION_SELECTION_ACTIVITY_OPTIONS
import vault.medialibrary.sync.temporal.identificationActivityOptions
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
    val summary: SyncResult = SyncResult(),
)

@WorkflowInterface
interface IdentificationWorkflow {
    @WorkflowMethod
    fun identify(batch: IdentificationBatch): SyncResult
}

private data class InFlightIdentification(
    val command: IdentificationCommand,
    val result: Promise<IdentificationOutcome>,
)

class IdentificationWorkflowImpl : IdentificationWorkflow {
    override fun identify(batch: IdentificationBatch): SyncResult {
        val policy = batch.policy
        val selection =
            Workflow.newActivityStub(
                IdentificationActivities::class.java,
                IDENTIFICATION_SELECTION_ACTIVITY_OPTIONS,
            )
        val operations =
            Workflow.newActivityStub(
                IdentificationActivities::class.java,
                identificationActivityOptions(policy),
            )
        var after = batch.after
        var summary = batch.summary
        while (true) {
            val entries = selection.select(batch.scope, after, policy.batchSize, policy.identificationVersion)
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
        operations: IdentificationActivities,
        selection: IdentificationActivities,
        initialSummary: SyncResult,
    ): SyncResult {
        val remaining = ArrayDeque(entries)
        val inFlight = mutableListOf<InFlightIdentification>()
        var summary = initialSummary
        var cancellation: CanceledFailure? = null

        while (inFlight.isNotEmpty() || (cancellation == null && remaining.isNotEmpty())) {
            while (cancellation == null && inFlight.size < batch.policy.concurrency && remaining.isNotEmpty()) {
                val id = remaining.removeFirst()
                val command = IdentificationCommand(batch.scope, id, batch.policy)
                val promise = Async.function(operations::identify, command)
                inFlight.add(InFlightIdentification(command, promise))
            }
            if (inFlight.isEmpty()) {
                break
            }
            try {
                Workflow.await { inFlight.any { it.result.isCompleted } }
            } catch (failure: CanceledFailure) {
                cancellation = failure
            }
            // Stop filling slots on cancellation, but drain every started activity.
            val iterator = inFlight.iterator()
            while (iterator.hasNext()) {
                val task = iterator.next()
                if (cancellation == null && !task.result.isCompleted) {
                    continue
                }
                iterator.remove()
                try {
                    summary = summary.record(settle(task, selection))
                } catch (failure: CanceledFailure) {
                    cancellation = failure
                }
            }
        }
        cancellation?.let { throw it }
        return summary
    }

    private fun settle(task: InFlightIdentification, selection: IdentificationActivities): IdentificationOutcome = try {
        task.result.get()
    } catch (failure: ActivityFailure) {
        val cause = failure.cause
        if (cause is CanceledFailure) {
            throw cause
        }
        selection.recordFailure(task.command)
    }
}
