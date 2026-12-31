package vault.medialibrary.simkl

import jakarta.validation.constraints.NotBlank
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import vault.medialibrary.http.requireHttpBaseUri
import java.net.URI
import java.time.Duration

private const val DEFAULT_REQUEST_TIMEOUT_SECONDS = 10L
private const val DEFAULT_REQUEST_INTERVAL_MILLIS = 110L
private const val DEFAULT_REQUEST_WAIT_TIMEOUT_SECONDS = 5L

@Validated
@ConfigurationProperties("app.simkl")
class SimklProperties(
    val issuer: URI = URI.create("https://simkl.com"),
    val clientId: String = "",
    @field:NotBlank
    val appName: String = "vault-local",
    @field:NotBlank
    val appVersion: String = "1.0",
    @field:NotBlank
    val scope: String = "media:read media:write",
    val writeInterval: Duration = Duration.ofMillis(1050),
    val writeLockoutDuration: Duration = Duration.ofSeconds(20),
    val authorizationLease: Duration = Duration.ofMinutes(1),
    val requestTimeout: Duration = Duration.ofSeconds(DEFAULT_REQUEST_TIMEOUT_SECONDS),
    val requestInterval: Duration = Duration.ofMillis(DEFAULT_REQUEST_INTERVAL_MILLIS),
    val requestWaitTimeout: Duration = Duration.ofSeconds(DEFAULT_REQUEST_WAIT_TIMEOUT_SECONDS),
) {
    val configured: Boolean get() = clientId.isNotBlank()

    init {
        require("media:read" in scope.split(" "))
        require(writeInterval.toMillis() >= 1 && writeLockoutDuration.seconds >= 1)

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
    }
}
