package vault.medialibrary.tmdb

import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.body
import org.springframework.web.util.UriComponentsBuilder
import tools.jackson.databind.JsonNode

internal class TmdbInvalidResponseException : RuntimeException("TMDB returned an invalid response")

@Component
class TmdbClient(
    builder: RestClient.Builder,
    private val settings: TmdbProperties,
) {
    private val http = builder.clone().build()
    private val images = TmdbImages(settings.imageBaseUrl, settings.backdropSize)

    fun searchMovies(query: String, page: Int? = null, year: String? = null): JsonNode =
        search("movie", query, page, year)

    fun searchTv(query: String, page: Int? = null): JsonNode = search("tv", query, page)

    fun searchMulti(query: String, page: Int? = null): JsonNode = search("multi", query, page)

    private fun search(kind: String, query: String, page: Int?, year: String? = null): JsonNode {
        val response = get("search/$kind", "query" to query, "page" to page, "year" to year)
        val results = response.path("results")
        if (!results.isArray || results.any { it.positiveId() == null }) {
            throw TmdbInvalidResponseException()
        }
        return response
    }

    fun movieEvidence(id: Long): JsonNode = details(id, "release_dates,alternative_titles,credits")

    fun movie(id: Long): TmdbMovie = details(id, "videos,images", "en,null").toMovie(id, images)

    fun movieCast(tmdbId: Long, limit: Int): List<CastMember> {
        if (tmdbId <= 0L || limit <= 0) {
            return emptyList()
        }
        val credits = get("movie/$tmdbId/credits")
        val cast = credits.path("cast")
        if (!cast.isArray) {
            return emptyList()
        }
        val profileBase = settings.imageBaseUrl.toString().trimEnd('/') + "/w300"
        return cast
            .mapNotNull { member ->
                if (!member.isObject) {
                    return@mapNotNull null
                }
                val id = member.path("id").asLong(0L)
                val name = member.textOrNull("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                if (id <= 0L) {
                    return@mapNotNull null
                }
                val character = member.textOrNull("character")?.takeIf { it.isNotBlank() }
                val profilePath =
                    member.textOrNull("profile_path")?.takeIf { it.startsWith("/") && !it.startsWith("//") }
                CastMember(
                    id = id,
                    name = name,
                    character = character,
                    profileUrl = profilePath?.let { "$profileBase$it" },
                )
            }.take(limit)
    }

    private fun details(id: Long, append: String, imageLanguages: String? = null): JsonNode {
        require(id > 0)
        val response = get("movie/$id", "append_to_response" to append, "include_image_language" to imageLanguages)
        if (response.positiveId() != id || response.textOrNull("title") == null) {
            throw TmdbInvalidResponseException()
        }
        return response
    }

    private fun get(path: String, vararg parameters: Pair<String, Any?>): JsonNode {
        // Treat braces and reserved characters in titles as data, never as URI templates.
        val uri = UriComponentsBuilder.fromUri(settings.baseUrl).path(path).queryParam("api_key", "{api_key}")
        val values = mutableMapOf<String, Any>("api_key" to settings.apiKey)
        for ((name, value) in parameters) {
            if (value != null) {
                uri.queryParam(name, "{$name}")
                values[name] = value
            }
        }
        return http
            .get()
            .uri(uri.encode().buildAndExpand(values).toUri())
            .retrieve()
            .body<JsonNode>()
            ?.takeIf { it.isObject } ?: throw TmdbInvalidResponseException()
    }
}

private fun JsonNode.positiveId(): Long? =
    path("id").takeIf { it.isIntegralNumber && it.canConvertToLong() }?.asLong()?.takeIf { it > 0 }

internal fun JsonNode.textOrNull(name: String): String? = path(name)
    .takeIf { it.isString }
    ?.asString()
    ?.trim()
    ?.takeIf { it.isNotEmpty() }
