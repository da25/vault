package vault.medialibrary.simkl

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Positive
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import vault.medialibrary.requireHttpBaseUri
import java.net.URI
import java.time.Duration

private const val DEFAULT_ACTIVITIES_CHECK_SECONDS = 60L
private const val DEFAULT_DETAIL_CONCURRENCY = 4
private const val DEFAULT_REQUEST_TIMEOUT_SECONDS = 10L
private const val DEFAULT_REFRESH_LEEWAY_HOURS = 24L
private const val DEFAULT_REQUEST_INTERVAL_MILLIS = 110L
private const val DEFAULT_REQUEST_WAIT_TIMEOUT_SECONDS = 5L
private const val DEFAULT_WRITE_INTERVAL_MILLIS = 1_050L
private const val DEFAULT_WRITE_LOCKOUT_SECONDS = 20L

@Validated
@ConfigurationProperties("app.simkl")
class SimklSettings(
    val issuer: URI = URI.create("https://simkl.com"),
    val clientId: String = "",
    @field:NotBlank
    val scope: String = "media:read media:write",
    @field:NotBlank
    val appName: String = "vault-local",
    @field:NotBlank
    val appVersion: String = "1.0",
    val activitiesCheckInterval: Duration = Duration.ofSeconds(DEFAULT_ACTIVITIES_CHECK_SECONDS),
    @field:Positive
    val detailConcurrency: Int = DEFAULT_DETAIL_CONCURRENCY,
    val requestTimeout: Duration = Duration.ofSeconds(DEFAULT_REQUEST_TIMEOUT_SECONDS),
    val tokenRefreshLeeway: Duration = Duration.ofHours(DEFAULT_REFRESH_LEEWAY_HOURS),
    val requestInterval: Duration = Duration.ofMillis(DEFAULT_REQUEST_INTERVAL_MILLIS),
    val requestWaitTimeout: Duration = Duration.ofSeconds(DEFAULT_REQUEST_WAIT_TIMEOUT_SECONDS),
    val writeInterval: Duration = Duration.ofMillis(DEFAULT_WRITE_INTERVAL_MILLIS),
    val writeLockoutDuration: Duration = Duration.ofSeconds(DEFAULT_WRITE_LOCKOUT_SECONDS),
) {
    init {
        requireHttpBaseUri(issuer, "app.simkl.issuer")
        require(requestTimeout.toMillis() in 1L..Int.MAX_VALUE.toLong()) {
            "app.simkl.request-timeout must be between 1ms and ${Int.MAX_VALUE}ms"
        }
        require(requestInterval >= Duration.ofMillis(1)) {
            "app.simkl.request-interval must be at least 1ms"
        }
        require(requestWaitTimeout >= requestInterval) {
            "app.simkl.request-wait-timeout must be at least app.simkl.request-interval"
        }
        require(!activitiesCheckInterval.isNegative && !activitiesCheckInterval.isZero) {
            "app.simkl.activities-check-interval must be positive"
        }
        require(!tokenRefreshLeeway.isNegative) {
            "app.simkl.token-refresh-leeway must not be negative"
        }
    }
}
