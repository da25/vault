package vault.medialibrary.sync.activities

import io.temporal.activity.Activity
import io.temporal.activity.ActivityInterface
import org.springframework.stereotype.Component
import vault.medialibrary.identification.IdentificationPolicy
import vault.medialibrary.inventory.ScanPolicy
import vault.medialibrary.inventory.ScanScope
import vault.medialibrary.inventory.persistence.InventoryScanRepository
import vault.medialibrary.inventory.scan.InventoryScanner
import vault.medialibrary.sync.temporal.effectiveDeadline
import vault.medialibrary.sync.workflows.SyncPass
import java.util.UUID

@ActivityInterface
interface InventoryActivities {
    fun preparePass(userId: UUID, connectionId: UUID): SyncPass

    fun initialize(scope: ScanScope)

    fun scan(scope: ScanScope): Long

    fun close(scope: ScanScope)
}

@Component("inventoryActivities")
internal class InventoryActivitiesImpl(
    private val inventory: InventoryScanRepository,
    private val scanner: InventoryScanner,
    private val scanPolicy: ScanPolicy,
    private val identification: IdentificationPolicy,
) : InventoryActivities {
    override fun preparePass(userId: UUID, connectionId: UUID): SyncPass {
        val request = inventory.currentRequest(userId, connectionId, scanPolicy)
        return SyncPass(ScanScope(request, inventory.allocateEpoch()), identification)
    }

    override fun initialize(scope: ScanScope) {
        inventory.initialize(scope)
    }

    override fun close(scope: ScanScope) {
        inventory.close(scope)
    }

    override fun scan(scope: ScanScope): Long {
        val context = Activity.getExecutionContext()
        val info = context.info
        return scanner.scan(scope, info.attempt, info.effectiveDeadline()) { context.heartbeat("scanning") }
    }
}
