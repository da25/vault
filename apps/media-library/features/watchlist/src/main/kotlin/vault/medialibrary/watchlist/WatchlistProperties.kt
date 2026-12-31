package vault.medialibrary.watchlist

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

@ConfigurationProperties("app.watchlist")
class WatchlistProperties(
    val activitiesCheckInterval: Duration = Duration.ofMinutes(15),
    val detailConcurrency: Int = 4,
    val metadata: WatchlistMetadataPolicy = WatchlistMetadataPolicy(),
    val tokenRefreshLeeway: Duration = Duration.ofHours(24),
) {
    init {
        require(activitiesCheckInterval.isPositive) { "app.watchlist.activities-check-interval must be positive" }
        require(detailConcurrency > 0) { "app.watchlist.detail-concurrency must be positive" }
        require(!tokenRefreshLeeway.isNegative) { "app.watchlist.token-refresh-leeway must not be negative" }
    }
}

class WatchlistMetadataPolicy(
    val recent: Duration = Duration.ofDays(7),
    val older: Duration = Duration.ofDays(90),
    val undated: Duration = Duration.ofDays(30),
    val missing: Duration = Duration.ofDays(1),
    val failed: Duration = Duration.ofMinutes(5),
) {
    init {
        require(listOf(recent, older, undated, missing, failed).all { it.isPositive }) {
            "app.watchlist.metadata intervals must be positive"
        }
    }
}
