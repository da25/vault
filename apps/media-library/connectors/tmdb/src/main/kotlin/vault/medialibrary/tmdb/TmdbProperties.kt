package vault.medialibrary.tmdb

import org.springframework.boot.context.properties.ConfigurationProperties
import vault.medialibrary.http.requireHttpBaseUri
import java.net.URI

@ConfigurationProperties("app.tmdb")
class TmdbProperties(
    val baseUrl: URI,
    val apiKey: String,
    val imageBaseUrl: URI = URI("https://image.tmdb.org/t/p/"),
    val backdropSize: String = "w1280",
) {
    init {
        require(apiKey.isNotBlank()) { "app.tmdb.api-key must be configured" }
        requireHttpBaseUri(baseUrl, "app.tmdb.base-url")
        requireHttpBaseUri(imageBaseUrl, "app.tmdb.image-base-url")
        require(backdropSize.matches(Regex("w[1-9][0-9]*|original"))) {
            "app.tmdb.backdrop-size must be a TMDB width or original"
        }
    }
}
