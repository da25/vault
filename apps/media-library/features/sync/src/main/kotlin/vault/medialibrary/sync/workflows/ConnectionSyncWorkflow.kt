package vault.medialibrary.sync.workflows

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonProperty
import io.temporal.workflow.SignalMethod
import io.temporal.workflow.Workflow
import io.temporal.workflow.WorkflowInterface
import io.temporal.workflow.WorkflowMethod
import vault.medialibrary.identification.IdentificationPolicy
import vault.medialibrary.inventory.ScanScope
import vault.medialibrary.sync.SYNC_MEMO_RESULT
import vault.medialibrary.sync.SyncResult
import vault.medialibrary.sync.activities.InventoryActivities
import vault.medialibrary.sync.temporal.SHORT_INVENTORY_ACTIVITY_OPTIONS
import vault.medialibrary.sync.temporal.childWorkflowOptions
import java.util.UUID

private const val SYNC_MEMO_EPOCH = "syncEpoch"

fun connectionSyncWorkflowId(userId: UUID, connectionId: UUID): String = "media-library/sync/$userId/$connectionId"

data class ConnectionSyncCommand
@JsonCreator
constructor(
    @param:JsonProperty("userId")
    val userId: UUID,
    @param:JsonProperty("connectionId")
    val connectionId: UUID,
    @param:JsonProperty("identificationTaskQueue")
    val identificationTaskQueue: String,
)

data class SyncPass
@JsonCreator
constructor(
    @param:JsonProperty("scope")
    val scope: ScanScope,
    @param:JsonProperty("identification")
    val identification: IdentificationPolicy,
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
            // A signal requests another pass, never permission to reuse an obsolete grant.
            val current = operations.preparePass(command.userId, command.connectionId)
            Workflow.upsertMemo(mapOf(SYNC_MEMO_EPOCH to current.scope.epoch))
            val scanner =
                Workflow.newChildWorkflowStub(
                    ConnectionScanWorkflow::class.java,
                    childWorkflowOptions("${info.workflowId}/${info.firstExecutionRunId}/scan/$pass", info.taskQueue),
                )
            val removed = scanner.scan(current.scope)
            val identifier =
                Workflow.newChildWorkflowStub(
                    IdentificationWorkflow::class.java,
                    childWorkflowOptions(
                        "${info.workflowId}/${info.firstExecutionRunId}/identify/$pass",
                        command.identificationTaskQueue,
                    ),
                )
            val identified = identifier.identify(IdentificationBatch(current.scope, current.identification))
            totalResult = totalResult + SyncResult(removed = removed) + identified
            Workflow.upsertMemo(mapOf(SYNC_MEMO_RESULT to totalResult))
            if (!resyncRequested) {
                return totalResult
            }
        }
    }
}
