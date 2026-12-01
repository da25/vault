package vault.medialibrary.sync

import io.github.oshai.kotlinlogging.KotlinLogging
import io.temporal.activity.ActivityInterface
import org.springframework.stereotype.Component
import vault.medialibrary.connection.ExpiredAuthorizationCleaner
import vault.medialibrary.inventory.InventoryRepository

private val logger = KotlinLogging.logger {}

@ActivityInterface
interface MaintenanceActivities {
    fun purgeExpiredAuthorizations(): Int

    fun purgeStaleEntries(batchSize: Int): Int
}

@Component("maintenanceActivities")
internal class MaintenanceActivitiesImpl(
    private val cleaners: List<ExpiredAuthorizationCleaner>,
    private val inventory: InventoryRepository,
) : MaintenanceActivities {
    override fun purgeExpiredAuthorizations(): Int {
        val removed = cleaners.sumOf { it.deleteExpired() }
        if (removed > 0) {
            logger.atInfo {
                message = "Expired device authorizations purged"
                payload = mapOf("count" to removed)
            }
        }
        return removed
    }

    override fun purgeStaleEntries(batchSize: Int): Int {
        val removed = inventory.purgeStaleEntries(batchSize)
        if (removed > 0) {
            logger.atInfo {
                message = "Stale debrid entries purged"
                payload = mapOf("count" to removed)
            }
        }
        return removed
    }
}
