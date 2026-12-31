package vault.medialibrary.sync.maintenance

import io.temporal.workflow.Workflow
import io.temporal.workflow.WorkflowInterface
import io.temporal.workflow.WorkflowMethod
import vault.medialibrary.sync.temporal.MAINTENANCE_ACTIVITY_OPTIONS
import vault.medialibrary.sync.temporal.STALE_ENTRY_PURGE_ACTIVITY_OPTIONS

internal const val EXPIRED_AUTHORIZATIONS_SCHEDULE_ID =
    "media-library/maintenance/purge-expired-authorizations"
internal const val EXPIRED_AUTHORIZATIONS_WORKFLOW_ID =
    "media-library/maintenance/purge-expired-authorizations"
internal const val STALE_ENTRIES_SCHEDULE_ID =
    "media-library/maintenance/purge-stale-entries"
internal const val STALE_ENTRIES_WORKFLOW_ID =
    "media-library/maintenance/purge-stale-entries"

@WorkflowInterface
interface MaintenanceWorkflow {
    @WorkflowMethod
    fun purgeExpiredAuthorizations(): Int
}

class MaintenanceWorkflowImpl : MaintenanceWorkflow {
    private val operations: MaintenanceActivities =
        Workflow.newActivityStub(MaintenanceActivities::class.java, MAINTENANCE_ACTIVITY_OPTIONS)

    override fun purgeExpiredAuthorizations(): Int = operations.purgeExpiredAuthorizations()
}

@WorkflowInterface
interface StaleEntryPurgeWorkflow {
    @WorkflowMethod
    fun purgeStaleEntries(previouslyDeleted: Int = 0): Int
}

class StaleEntryPurgeWorkflowImpl : StaleEntryPurgeWorkflow {
    private val operations: MaintenanceActivities =
        Workflow.newActivityStub(MaintenanceActivities::class.java, STALE_ENTRY_PURGE_ACTIVITY_OPTIONS)

    override fun purgeStaleEntries(previouslyDeleted: Int): Int {
        val batchSize = 500
        var total = previouslyDeleted
        while (true) {
            val deleted = operations.purgeStaleEntries(batchSize)
            total += deleted
            if (deleted < batchSize) {
                return total
            }
            if (Workflow.getInfo().isContinueAsNewSuggested) {
                Workflow.continueAsNew(total)
            }
        }
    }
}
