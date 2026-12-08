package vault.medialibrary.tmdb

import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.body
import org.springframework.web.util.UriComponentsBuilder
import tools.jackson.databind.JsonNode
import tools.jackson.databind.node.StringNode
import vault.medialibrary.MediaCatalog
import vault.medialibrary.MovieMetadata
import java.time.LocalDate
import java.time.format.DateTimeParseException

private const val API_KEY_PARAM = "api_key"
private const val APPEND_TO_RESPONSE_PARAM = "append_to_response"
private const val MOVIE_DETAILS_APPEND = "release_dates,alternative_titles,credits"
private const val CANONICAL_MOVIE_APPEND = "videos,images"
private const val INCLUDE_IMAGE_LANGUAGE_PARAM = "include_image_language"
private const val ENGLISH_IMAGE_LANGUAGES = "en,null"
private const val TRAILER_SITE = "YouTube"
private const val TRAILER_TYPE = "Trailer"
private const val ENGLISH_LANGUAGE = "en"

internal class TmdbInvalidResponse : RuntimeException("TMDB returned an invalid response")

@Component
class TmdbClient(
    builder: RestClient.Builder,
    private val settings: TmdbSettings,
    private val fanart: FanartClient,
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
        params.putIfAbsent(APPEND_TO_RESPONSE_PARAM, StringNode.valueOf(MOVIE_DETAILS_APPEND))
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
                .queryParam(API_KEY_PARAM, "{$API_KEY_PARAM}")
        val values = mutableMapOf<String, Any>(API_KEY_PARAM to settings.apiKey)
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
                    APPEND_TO_RESPONSE_PARAM to StringNode.valueOf(CANONICAL_MOVIE_APPEND),
                    INCLUDE_IMAGE_LANGUAGE_PARAM to StringNode.valueOf(ENGLISH_IMAGE_LANGUAGES),
                ),
            )
        if (!detail.path("id").isIntegralNumber || detail.path("id").asLong() != id) {
            throw TmdbInvalidResponse()
        }
        val title = detail.optionalText("title")?.takeIf { it.isNotBlank() } ?: throw TmdbInvalidResponse()
        val trailer = selectTrailer(detail.path("videos"))
        val artworkUrl =
            fanart.movieThumb(id)
                ?: selectEnglishBackdropPath(detail.path("images"))?.let(settings::backdropUrl)
                ?: detail.optionalText("backdrop_path")?.let(settings::backdropUrl)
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
            backdropUrl = artworkUrl,
            youtubeTrailerKey = trailer,
        )
    }

    private fun selectTrailer(videos: JsonNode): String? {
        if (videos.isMissingNode || videos.isNull) {
            return null
        }
        if (!videos.isObject || !videos.path("results").isArray) {
            throw TmdbInvalidResponse()
        }
        val candidates =
            videos.path("results").mapNotNull { item ->
                if (!item.isObject) {
                    throw TmdbInvalidResponse()
                }
                val site = item.optionalText("site")
                val type = item.optionalText("type")
                val key = item.optionalText("key")?.takeIf { it.isNotBlank() }
                if (site == TRAILER_SITE && type == TRAILER_TYPE && key != null) {
                    TrailerCandidate(
                        key = key,
                        official = item.path("official").asBoolean(false),
                        english = item.optionalText("iso_639_1") == ENGLISH_LANGUAGE,
                    )
                } else {
                    null
                }
            }
        return candidates
            .maxWithOrNull(compareBy({ it.official }, { it.english }, { it.key }))
            ?.key
    }

    private fun selectEnglishBackdropPath(images: JsonNode): String? {
        if (images.isMissingNode || images.isNull || !images.isObject) {
            return null
        }
        val backdrops = images.path("backdrops")
        if (!backdrops.isArray) {
            return null
        }
        val candidates =
            backdrops.mapNotNull { item ->
                if (!item.isObject) {
                    return@mapNotNull null
                }
                val lang = item.optionalText("iso_639_1")
                val path = item.optionalText("file_path")?.takeIf { it.startsWith("/") && !it.startsWith("//") }
                if (lang == ENGLISH_LANGUAGE && path != null) {
                    BackdropCandidate(
                        path = path,
                        voteCount = item.path("vote_count").asInt(0),
                        voteAverage = item.path("vote_average").asDouble(0.0),
                    )
                } else {
                    null
                }
            }
        return candidates
            .maxWithOrNull(compareBy({ it.voteCount }, { it.voteAverage }, { it.path }))
            ?.path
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

    private data class TrailerCandidate(
        val key: String,
        val official: Boolean,
        val english: Boolean,
    )

    private data class BackdropCandidate(
        val path: String,
        val voteCount: Int,
        val voteAverage: Double,
    )
}
