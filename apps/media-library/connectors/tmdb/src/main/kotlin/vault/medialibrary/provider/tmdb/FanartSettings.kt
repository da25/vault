package vault.medialibrary.provider.tmdb

import jakarta.validation.constraints.NotBlank
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import vault.medialibrary.requireHttpBaseUri
import java.net.URI

@Validated
@ConfigurationProperties("app.fanart")
class FanartSettings(
    val baseUrl: URI = URI("https://webservice.fanart.tv/v3/"),
    @get:NotBlank
    val apiKey: String,
) {
    init {
        require(apiKey.isNotBlank()) { "app.fanart.api-key must be configured" }
        requireHttpBaseUri(baseUrl, "app.fanart.base-url")
    }
}
