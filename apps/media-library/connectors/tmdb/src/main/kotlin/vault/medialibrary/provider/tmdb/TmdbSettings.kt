package vault.medialibrary.provider.tmdb

import jakarta.validation.constraints.NotBlank
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import vault.medialibrary.requireHttpBaseUri
import java.net.URI

@Validated
@ConfigurationProperties("app.tmdb")
class TmdbSettings(
    val baseUrl: URI,
    @get:NotBlank
    val apiKey: String,
    val imageBaseUrl: URI = URI("https://image.tmdb.org/t/p/"),
    @get:NotBlank
    val backdropSize: String = "w1280",
) {
    init {
        require(apiKey.isNotBlank()) { "app.tmdb.api-key must be configured" }
        requireHttpBaseUri(baseUrl, "app.tmdb.base-url")
        requireHttpBaseUri(imageBaseUrl, "app.tmdb.image-base-url")
        require(backdropSize.isNotBlank() && !backdropSize.contains('/')) {
            "app.tmdb.backdrop-size must be a single nonblank path segment"
        }
    }

    fun backdropUrl(path: String): String {
        val base = imageBaseUrl.toString().trimEnd('/')
        return "$base/$backdropSize$path"
    }
}
