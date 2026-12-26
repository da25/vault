package vault.medialibrary.sync

import io.temporal.workflow.Workflow
import io.temporal.workflow.WorkflowInterface
import io.temporal.workflow.WorkflowMethod

internal const val SIMKL_MEDIA_BACKFILL_WORKFLOW_ID = "backfill-simkl-canonical-media-v1"

@WorkflowInterface
interface SimklMediaBackfillWorkflow {
    @WorkflowMethod
    fun backfill(): Int
}

class SimklMediaBackfillWorkflowImpl : SimklMediaBackfillWorkflow {
    private val operations: MaintenanceActivities =
        Workflow.newActivityStub(MaintenanceActivities::class.java, SIMKL_BACKFILL_ACTIVITY_OPTIONS)

    override fun backfill(): Int {
        val batchSize = 25
        var total = 0
        while (true) {
            val processed = operations.backfillSimklMediaBatch(batchSize)
            total += processed
            if (processed < batchSize) {
                return total
            }
        }
    }
}
