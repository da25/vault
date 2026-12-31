package vault.medialibrary.sync.maintenance

import io.github.oshai.kotlinlogging.KotlinLogging
import io.temporal.activity.ActivityInterface
import org.springframework.stereotype.Component
import vault.medialibrary.connection.authorization.AccountAuthorizationRepository
import vault.medialibrary.inventory.persistence.InventoryCleanup

private val logger = KotlinLogging.logger {}

@ActivityInterface
interface MaintenanceActivities {
    fun purgeExpiredAuthorizations(): Int

    fun purgeStaleEntries(batchSize: Int): Int
}

@Component("maintenanceActivities")
internal class MaintenanceActivitiesImpl(
    private val authorizations: AccountAuthorizationRepository,
    private val cleanup: InventoryCleanup,
) : MaintenanceActivities {
    override fun purgeExpiredAuthorizations(): Int {
        val removed = authorizations.deleteExpired()
        if (removed > 0) {
            logger.atInfo {
                message = "Expired device authorizations purged"
                payload = mapOf("count" to removed)
            }
        }
        return removed
    }

    override fun purgeStaleEntries(batchSize: Int): Int {
        val removed = cleanup.purgeStaleEntries(batchSize)
        if (removed > 0) {
            logger.atInfo {
                message = "Stale inventory entries purged"
                payload = mapOf("count" to removed)
            }
        }
        return removed
    }
}
