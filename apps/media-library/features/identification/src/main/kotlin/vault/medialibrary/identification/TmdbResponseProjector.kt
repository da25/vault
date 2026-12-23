package vault.medialibrary.identification

import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import kotlin.math.roundToInt

private const val MAX_SEARCH_RESULTS = 10
private const val MAX_SEARCH_OVERVIEW_CHARS = 180
private const val MAX_DETAIL_OVERVIEW_CHARS = 300
private const val MAX_TOP_CAST = 6
private const val MAX_WRITERS = 3
private const val MAX_ALT_TITLES = 12
private val WRITER_JOBS = setOf("Writer", "Screenplay")

/**
 * Projects raw TMDB search and detail payloads into compact JSON containing only the fields
 * needed for media identification (directors, top cast, release years, alt titles, short overview).
 *
 * Cuts typical `tmdb_movie_details` payloads from 10k-25k tokens down to ~250-400 tokens.
 */
internal object TmdbResponseProjector {
    fun projectSearch(mapper: JsonMapper, raw: JsonNode): JsonNode {
        val out = linkedMapOf<String, Any?>()
        val page = raw.path("page").takeIf { it.isIntegralNumber }?.asInt()
        val totalPages = raw.path("total_pages").takeIf { it.isIntegralNumber }?.asInt()
        if (totalPages != null && totalPages > 1) {
            if (page != null) {
                out["page"] = page
            }
            out["total_pages"] = totalPages
        }
        if (raw.path("total_results").isIntegralNumber) {
            out["total_results"] = raw.path("total_results").asInt()
        }
        val results =
            raw
                .path("results")
                .toList()
                .take(MAX_SEARCH_RESULTS)
                .map { item ->
                    projectSearchItem(item)
                }
        out["results"] = results
        return mapper.valueToTree(out)
    }

    fun projectMovieDetails(mapper: JsonMapper, raw: JsonNode): JsonNode {
        val out = linkedMapOf<String, Any?>()
        putIfPositiveLong(out, "id", raw.path("id"))
        putIfNonBlank(out, "imdb_id", raw.path("imdb_id"))
        val title = raw.path("title").optionalText()
        if (title != null) {
            out["title"] = title
        }
        val originalTitle = raw.path("original_title").optionalText()
        if (originalTitle != null && originalTitle != title) {
            out["original_title"] = originalTitle
        }
        putIfNonBlank(out, "original_language", raw.path("original_language"))
        putIfNonBlank(out, "release_date", raw.path("release_date"))
        if (raw.path("runtime").isIntegralNumber && raw.path("runtime").asInt() > 0) {
            out["runtime"] = raw.path("runtime").asInt()
        }
        putIfNonBlank(out, "status", raw.path("status"))
        putIfNonBlank(out, "tagline", raw.path("tagline"))
        raw.path("overview").optionalText()?.let { overview ->
            out["overview"] = truncate(overview, MAX_DETAIL_OVERVIEW_CHARS)
        }
        val genres =
            raw
                .path("genres")
                .toList()
                .mapNotNull { it.path("name").optionalText() }
                .distinct()
        if (genres.isNotEmpty()) {
            out["genres"] = genres
        }
        val countries =
            raw
                .path("production_countries")
                .toList()
                .mapNotNull { it.path("iso_3166_1").optionalText() }
                .distinct()
        if (countries.isNotEmpty()) {
            out["production_countries"] = countries
        }
        val credits = raw.path("credits")
        if (credits.isObject) {
            val directors =
                credits
                    .path("crew")
                    .toList()
                    .filter { it.path("job").optionalText() == "Director" }
                    .mapNotNull { it.path("name").optionalText() }
                    .distinct()
            if (directors.isNotEmpty()) {
                out["directors"] = directors
            }
            val writers =
                credits
                    .path("crew")
                    .toList()
                    .filter { it.path("job").optionalText() in WRITER_JOBS }
                    .mapNotNull { it.path("name").optionalText() }
                    .distinct()
                    .take(MAX_WRITERS)
            if (writers.isNotEmpty()) {
                out["writers"] = writers
            }
            val cast =
                credits
                    .path("cast")
                    .toList()
                    .mapNotNull { it.path("name").optionalText() }
                    .distinct()
                    .take(MAX_TOP_CAST)
            if (cast.isNotEmpty()) {
                out["top_cast"] = cast
            }
        }
        val altTitles =
            raw
                .path("alternative_titles")
                .path("titles")
                .toList()
                .mapNotNull { it.path("title").optionalText() }
                .filter { it != title && it != originalTitle }
                .distinct()
                .take(MAX_ALT_TITLES)
        if (altTitles.isNotEmpty()) {
            out["alternative_titles"] = altTitles
        }
        val releaseYears =
            raw
                .path("release_dates")
                .path("results")
                .toList()
                .flatMap { country -> country.path("release_dates").toList() }
                .mapNotNull { entry ->
                    entry
                        .path("release_date")
                        .optionalText()
                        ?.take(4)
                        ?.toIntOrNull()
                }.distinct()
                .sorted()
        if (releaseYears.isNotEmpty()) {
            out["release_years"] = releaseYears
        }
        return mapper.valueToTree(out)
    }

    private fun projectSearchItem(item: JsonNode): Map<String, Any?> {
        val projected = linkedMapOf<String, Any?>()
        putIfPositiveLong(projected, "id", item.path("id"))
        putIfNonBlank(projected, "media_type", item.path("media_type"))
        val title = item.path("title").optionalText()
        val name = item.path("name").optionalText()
        if (title != null) {
            projected["title"] = title
        } else if (name != null) {
            projected["name"] = name
        }
        val originalTitle = item.path("original_title").optionalText()
        if (originalTitle != null && originalTitle != title) {
            projected["original_title"] = originalTitle
        }
        val originalName = item.path("original_name").optionalText()
        if (originalName != null && originalName != name) {
            projected["original_name"] = originalName
        }
        putIfNonBlank(projected, "original_language", item.path("original_language"))
        putIfNonBlank(projected, "release_date", item.path("release_date"))
        putIfNonBlank(projected, "first_air_date", item.path("first_air_date"))
        if (item.path("popularity").isNumber) {
            projected["popularity"] = (item.path("popularity").asDouble() * 10.0).roundToInt() / 10.0
        }
        item.path("overview").optionalText()?.let { overview ->
            projected["overview"] = truncate(overview, MAX_SEARCH_OVERVIEW_CHARS)
        }
        return projected
    }

    private fun putIfPositiveLong(target: MutableMap<String, Any?>, key: String, node: JsonNode) {
        if (node.isIntegralNumber && node.asLong() > 0) {
            target[key] = node.asLong()
        }
    }

    private fun putIfNonBlank(target: MutableMap<String, Any?>, key: String, node: JsonNode) {
        node.optionalText()?.let { value ->
            target[key] = value
        }
    }

    private fun JsonNode.optionalText(): String? =
        takeIf { it.isString }?.asString()?.trim()?.takeIf { it.isNotEmpty() }

    private fun truncate(text: String, maxChars: Int): String = if (text.length <= maxChars) {
        text
    } else {
        text.take(maxChars - 1).trimEnd() + "…"
    }
}
