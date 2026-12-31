package vault.medialibrary.realdebrid.client

import org.springframework.boot.context.properties.ConfigurationProperties
import vault.medialibrary.http.requireHttpBaseUri
import java.net.URI
import java.time.Duration

@ConfigurationProperties("app.real-debrid")
class RealDebridProperties(
    val clientId: String,
    val oauthUrl: URI,
    val requestInterval: Duration,
    val requestWaitTimeout: Duration,
) {
    init {
        require(clientId.isNotBlank()) { "app.real-debrid.client-id must be nonblank" }
        requireHttpBaseUri(oauthUrl, "app.real-debrid.oauth-url")
        require(requestInterval >= Duration.ofMillis(1)) { "app.real-debrid.request-interval must be at least 1ms" }
        require(requestWaitTimeout >= requestInterval) {
            "app.real-debrid.request-wait-timeout must be at least request-interval"
        }
    }
}
