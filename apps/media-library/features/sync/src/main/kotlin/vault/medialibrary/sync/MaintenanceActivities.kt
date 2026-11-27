package vault.medialibrary.sync

import io.github.oshai.kotlinlogging.KotlinLogging
import io.temporal.activity.ActivityInterface
import org.springframework.stereotype.Component
import vault.medialibrary.connection.ExpiredAuthorizationCleaner

private val logger = KotlinLogging.logger {}

@ActivityInterface
interface MaintenanceOperations {
    fun purgeExpiredAuthorizations(): Int
}

@Component
internal class MaintenanceActivities(private val cleaners: List<ExpiredAuthorizationCleaner>) : MaintenanceOperations {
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
}
