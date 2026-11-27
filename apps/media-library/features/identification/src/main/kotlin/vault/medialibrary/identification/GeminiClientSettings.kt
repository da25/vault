package vault.medialibrary.identification

import org.hibernate.validator.constraints.time.DurationMin
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import vault.medialibrary.requireHttpBaseUri
import java.net.URI
import java.time.Duration

@Validated
@ConfigurationProperties("app.gemini")
class GeminiClientSettings(
    val baseUrl: URI,
    @get:DurationMin(millis = 1)
    val requestTimeout: Duration,
) {
    init {
        requireHttpBaseUri(baseUrl, "app.gemini.base-url")
        require(requestTimeout.toMillis() in 1..Int.MAX_VALUE.toLong()) {
            "app.gemini.request-timeout must be between 1ms and 2147483647ms"
        }
    }
}
