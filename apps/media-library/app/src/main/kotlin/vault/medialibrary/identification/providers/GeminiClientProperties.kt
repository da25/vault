package vault.medialibrary.identification.providers

import org.hibernate.validator.constraints.time.DurationMin
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import vault.medialibrary.http.requireHttpBaseUri
import java.net.URI
import java.time.Duration

enum class GeminiServiceTier {
    STANDARD,
    FLEX,
}

@Validated
@ConfigurationProperties("app.gemini")
class GeminiClientProperties(
    val baseUrl: URI,
    @get:DurationMin(millis = 1)
    val requestTimeout: Duration,
    val serviceTier: GeminiServiceTier = GeminiServiceTier.STANDARD,
) {
    init {
        requireHttpBaseUri(baseUrl, "app.gemini.base-url")
        require(requestTimeout.toMillis() in 1..Int.MAX_VALUE.toLong()) {
            "app.gemini.request-timeout must be between 1ms and 2147483647ms"
        }
    }
}
