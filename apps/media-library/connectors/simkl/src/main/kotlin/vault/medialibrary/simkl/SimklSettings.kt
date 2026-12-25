package vault.medialibrary.simkl

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Positive
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import java.net.URI
import java.time.Duration

private const val DEFAULT_ACTIVITIES_CHECK_SECONDS = 60L
private const val DEFAULT_DETAIL_CONCURRENCY = 4
private const val DEFAULT_REQUEST_TIMEOUT_SECONDS = 10L
private const val DEFAULT_REFRESH_LEEWAY_HOURS = 24L
private const val DEFAULT_REQUEST_INTERVAL_MILLIS = 110L
private const val DEFAULT_REQUEST_WAIT_TIMEOUT_SECONDS = 5L

@Validated
@ConfigurationProperties("app.simkl")
class SimklSettings(
    val issuer: URI = URI.create("https://simkl.com"),
    val clientId: String = "",
    @field:NotBlank
    val scope: String = "media:read",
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
)
