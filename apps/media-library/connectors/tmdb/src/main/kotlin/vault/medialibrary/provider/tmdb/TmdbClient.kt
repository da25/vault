package vault.medialibrary.provider.tmdb

import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.body
import org.springframework.web.util.UriComponentsBuilder
import tools.jackson.databind.JsonNode
import tools.jackson.databind.node.StringNode
import java.time.LocalDate
import java.time.format.DateTimeParseException

internal class TmdbInvalidResponse : RuntimeException("TMDB returned an invalid response")

@Component
class TmdbClient(
    builder: RestClient.Builder,
    private val settings: TmdbSettings,
) : MediaCatalog {
    private val http =
        builder
            .clone()
            .baseUrl(settings.baseUrl.toString())
            .build()

    override fun searchMovies(arguments: Map<String, JsonNode>): JsonNode = get("search/movie", arguments)

    override fun searchTv(arguments: Map<String, JsonNode>): JsonNode = get("search/tv", arguments)

    override fun searchMulti(arguments: Map<String, JsonNode>): JsonNode = get("search/multi", arguments)

    override fun movieDetails(id: Long, arguments: Map<String, JsonNode>): JsonNode {
        val params = arguments.toMutableMap()
        params.putIfAbsent("append_to_response", StringNode.valueOf("release_dates,alternative_titles,credits"))
        return get("movie/$id", params).also {
            check(it.path("id").asLong() == id) { "TMDB identity mismatch" }
        }
    }

    internal fun get(path: String, arguments: Map<String, JsonNode> = emptyMap()): JsonNode {
        // Expand encoded values, never interpret a model-supplied title as a URI template.
        val uri =
            UriComponentsBuilder
                .fromUri(settings.baseUrl)
                .path(path)
                .queryParam("api_key", "{api_key}")
        val values = mutableMapOf<String, Any>("api_key" to settings.apiKey)
        arguments.forEach { (name, value) ->
            uri.queryParam(name, "{$name}")
            values[name] = if (value.isString) {
                value.asString()
            } else {
                value.toString()
            }
        }
        val response =
            http
                .get()
                .uri(
                    uri
                        .encode()
                        .buildAndExpand(values)
                        .toUri(),
                ).retrieve()
                .body<JsonNode>()
                ?: throw TmdbInvalidResponse()
        if (!response.isObject) {
            throw TmdbInvalidResponse()
        }
        if (path.startsWith("search/")) {
            val results = response.path("results")
            if (!results.isArray ||
                results.any { !it.isObject || !it.path("id").isIntegralNumber || it.path("id").asLong() <= 0 }
            ) {
                throw TmdbInvalidResponse()
            }
        }
        return response
    }

    override fun canonicalMovie(id: Long): MovieMetadata {
        val detail =
            get(
                "movie/$id",
                mapOf(
                    "append_to_response" to
                        StringNode
                            .valueOf("videos"),
                ),
            )
        if (!detail.path("id").isIntegralNumber || detail.path("id").asLong() != id) {
            throw TmdbInvalidResponse()
        }
        val title = detail.optionalText("title")?.takeIf { it.isNotBlank() } ?: throw TmdbInvalidResponse()
        val path = detail.optionalText("backdrop_path")
        val videos = detail.path("videos")
        if (!videos.isMissingNode && (!videos.isObject || !videos.path("results").isArray)) {
            throw TmdbInvalidResponse()
        }
        val trailer =
            videos
                .path("results")
                .firstOrNull {
                    if (!it.isObject) {
                        throw TmdbInvalidResponse()
                    }
                    it.optionalText("site") == "YouTube" && it.optionalText("type") == "Trailer"
                }?.optionalText("key")
        val date = detail.optionalText("release_date")
        val year =
            try {
                date?.takeIf { it.isNotBlank() }?.let { LocalDate.parse(it).year }
            } catch (_: DateTimeParseException) {
                throw TmdbInvalidResponse()
            }
        return MovieMetadata(
            tmdbId = id,
            imdbId = detail.optionalText("imdb_id"),
            title = title,
            year = year,
            backdropUrl = path?.let(settings::backdropUrl),
            youtubeTrailerKey = trailer,
        )
    }

    private fun JsonNode.optionalText(name: String): String? {
        val value = path(name)
        if (value.isMissingNode || value.isNull) {
            return null
        }
        if (!value.isString) {
            throw TmdbInvalidResponse()
        }
        return value.asString()
    }
}
