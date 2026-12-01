package vault.medialibrary.sync

import io.temporal.activity.Activity
import io.temporal.activity.ActivityInterface
import org.springframework.stereotype.Component
import vault.medialibrary.inventory.InventoryRepository
import vault.medialibrary.inventory.InventoryScanner
import vault.medialibrary.inventory.ScanScope

@ActivityInterface
interface InventoryActivities {
    fun allocateEpoch(): Long

    fun initialize(scope: ScanScope)

    fun scan(scope: ScanScope): Long

    fun close(scope: ScanScope)
}

@Component("inventoryActivities")
class InventoryActivitiesImpl(
    private val inventory: InventoryRepository,
    private val scanner: InventoryScanner,
) : InventoryActivities {
    override fun allocateEpoch(): Long = inventory.allocateEpoch()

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
