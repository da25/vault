package vault.medialibrary.simkl.sync

import java.time.OffsetDateTime

/** Secret-bearing types intentionally use plain classes so tokens never leak via generated `toString()`. */
class SimklCredentials(val accessToken: String)

data class SimklActivities(
    val all: String?,
    val moviesAll: String?,
    val planned: String? = null,
    val completed: String? = null,
    val dropped: String? = null,
    val removed: String? = null,
)

data class SimklMovieListItem(
    val simklId: Long,
    val status: SimklMovieStatus,
    val slug: String?,
    val imdbId: String?,
    val title: String,
    val year: Int?,
    val posterPath: String?,
    val addedAt: OffsetDateTime?,
    val watchedAt: OffsetDateTime? = null,
    val tmdbId: Long? = null,
)

enum class SimklMovieStatus(val code: String) {
    PLAN_TO_WATCH("plantowatch"),
    COMPLETED("completed"),
    DROPPED("dropped"),
}
