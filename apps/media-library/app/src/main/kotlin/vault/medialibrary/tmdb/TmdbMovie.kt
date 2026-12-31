package vault.medialibrary.tmdb

import tools.jackson.databind.JsonNode
import java.time.LocalDate
import java.time.format.DateTimeParseException

data class TmdbMovie(
    val tmdbId: Long,
    val title: String,
    val imdbId: String? = null,
    val releasedDate: LocalDate? = null,
    val runtimeMinutes: Int? = null,
    val genres: List<String> = emptyList(),
    val posterUrl: String? = null,
    val backdropUrl: String? = null,
    val youtubeTrailerKey: String? = null,
) {
    init {
        require(tmdbId > 0)
        require(title.isNotBlank())
    }
}

internal fun JsonNode.toMovie(id: Long, images: TmdbImages): TmdbMovie = TmdbMovie(
    tmdbId = id,
    title = textOrNull("title") ?: throw TmdbInvalidResponseException(),
    imdbId = textOrNull("imdb_id"),
    releasedDate = try {
        textOrNull("release_date")?.let(LocalDate::parse)
    } catch (_: DateTimeParseException) {
        null
    },
    runtimeMinutes = path("runtime").takeIf { it.isIntegralNumber && it.canConvertToInt() }?.asInt()?.takeIf { it > 0 },
    genres = path("genres")
        .takeIf { it.isArray }
        ?.mapNotNull { it.textOrNull("name") }
        ?.distinct()
        .orEmpty(),
    posterUrl = images.poster(this),
    backdropUrl = images.backdrop(this),
    youtubeTrailerKey = selectTrailer(path("videos").path("results")),
)

private val videoKey = Regex("[a-zA-Z0-9_-]+")

internal fun selectTrailer(videos: JsonNode): String? = videos
    .takeIf { it.isArray }
    ?.filter {
        it.textOrNull("site") == "YouTube" && it.textOrNull("type") == "Trailer" &&
            it.textOrNull("key")?.matches(videoKey) == true
    }?.maxWithOrNull(
        compareBy({
            it.path("official").asBoolean(false)
        }, { it.textOrNull("iso_639_1") == "en" }, { it.textOrNull("key") }),
    )?.textOrNull("key")
