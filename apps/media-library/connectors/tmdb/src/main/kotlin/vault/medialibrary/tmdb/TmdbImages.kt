package vault.medialibrary.tmdb

import tools.jackson.databind.JsonNode
import java.net.URI

private val imagePath = Regex("/[A-Za-z0-9_-]+[.][A-Za-z0-9]+")

internal class TmdbImages(
    baseUrl: URI,
    private val backdropSize: String,
) {
    private val base = baseUrl.toString().trimEnd('/')

    fun poster(movie: JsonNode): String? = movie.image("poster_path")?.let { "$base/w500$it" }

    fun backdrop(movie: JsonNode): String? {
        val candidates = movie
            .path("images")
            .path("backdrops")
            .takeIf { it.isArray }
            ?.filter { it.image("file_path") != null }
            .orEmpty()
        val priority =
            compareBy<JsonNode>({
                it.path("vote_count").asInt(0)
            }, { it.path("vote_average").asDouble(0.0) }, { it.image("file_path") })
        val path = candidates.filter { it.textOrNull("iso_639_1") == "en" }.maxWithOrNull(priority)?.image("file_path")
            ?: candidates.filter { it.path("iso_639_1").isNull }.maxWithOrNull(priority)?.image("file_path")
            ?: movie.image("backdrop_path")
            ?: candidates.maxWithOrNull(priority)?.image("file_path")
        return path?.let { "$base/$backdropSize$it" }
    }

    private fun JsonNode.image(name: String): String? = textOrNull(name)?.takeIf { it.matches(imagePath) }
}
