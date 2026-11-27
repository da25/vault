package vault.medialibrary.provider.realdebrid

import jakarta.validation.constraints.NotBlank
import org.hibernate.validator.constraints.time.DurationMin
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import vault.medialibrary.requireHttpBaseUri
import java.net.URI
import java.time.Duration

@Validated
@ConfigurationProperties("app.real-debrid")
class RealDebridSettings(
    @get:NotBlank
    val clientId: String,
    val oauthUrl: URI,
    @get:DurationMin(millis = 1)
    val requestInterval: Duration,
    @get:DurationMin(millis = 1)
    val requestWaitTimeout: Duration,
) {
    init {
        require(clientId.isNotBlank()) { "app.real-debrid.client-id must be nonblank" }
        requireHttpBaseUri(oauthUrl, "app.real-debrid.oauth-url")
        require(requestInterval >= Duration.ofMillis(1) && requestWaitTimeout >= requestInterval) {
            "app.real-debrid.request-wait-timeout must be at least request-interval (>= 1ms)"
        }
    }
}
