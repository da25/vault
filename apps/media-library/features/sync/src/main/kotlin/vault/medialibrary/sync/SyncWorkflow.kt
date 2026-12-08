package vault.medialibrary.sync

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonProperty
import io.temporal.workflow.SignalMethod
import io.temporal.workflow.Workflow
import io.temporal.workflow.WorkflowInterface
import io.temporal.workflow.WorkflowMethod
import vault.medialibrary.identification.IdentificationPolicy
import vault.medialibrary.inventory.ScanRequest
import vault.medialibrary.inventory.ScanScope
import java.util.UUID

private const val SYNC_MEMO_EPOCH = "syncEpoch"

fun connectionSyncWorkflowId(userId: UUID, connectionId: UUID): String = "media-library/sync/$userId/$connectionId"

data class ConnectionSyncCommand
@JsonCreator
constructor(
    @param:JsonProperty("request")
    val request: ScanRequest,
    @param:JsonProperty("identification")
    val identification: IdentificationPolicy,
    @param:JsonProperty("identificationTaskQueue")
    val identificationTaskQueue: String,
)

@WorkflowInterface
interface ConnectionSyncWorkflow {
    @WorkflowMethod
    fun sync(command: ConnectionSyncCommand): SyncResult

    @SignalMethod
    fun requestResync()
}

class ConnectionSyncWorkflowImpl : ConnectionSyncWorkflow {
    private var resyncRequested = false

    override fun requestResync() {
        resyncRequested = true
    }

    override fun sync(command: ConnectionSyncCommand): SyncResult {
        val info = Workflow.getInfo()
        val operations = Workflow.newActivityStub(InventoryActivities::class.java, SHORT_INVENTORY_ACTIVITY_OPTIONS)
        var pass = 0
        var totalResult = SyncResult()
        while (true) {
            resyncRequested = false
            pass += 1
            val epoch = operations.allocateEpoch()
            Workflow.upsertMemo(mapOf(SYNC_MEMO_EPOCH to epoch))
            val scope = ScanScope(command.request, epoch)
            val scanner =
                Workflow.newChildWorkflowStub(
                    ConnectionScanWorkflow::class.java,
                    childWorkflowOptions("${info.workflowId}/${info.firstExecutionRunId}/scan/$pass", info.taskQueue),
                )
            val scanned = scanner.scan(scope)
            val identifier =
                Workflow.newChildWorkflowStub(
                    IdentificationWorkflow::class.java,
                    childWorkflowOptions(
                        "${info.workflowId}/${info.firstExecutionRunId}/identify/$pass",
                        command.identificationTaskQueue,
                    ),
                )
            val identified = identifier.identify(IdentificationBatch(scanned.scope, command.identification))
            totalResult = totalResult + SyncResult(removed = scanned.removed) + identified
            Workflow.upsertMemo(mapOf(SYNC_MEMO_RESULT to totalResult))
            if (!resyncRequested) {
                return totalResult
            }
        }
    }
}
