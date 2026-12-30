package vault.medialibrary.simkl.catalog

import java.time.LocalDate

data class SimklMovieDetail(
    val simklId: Long,
    val title: String? = null,
    val year: Int? = null,
    val recommendations: List<SimklRecommendedMovie> = emptyList(),
    val similar: List<SimklRecommendedMovie> = emptyList(),
    val slug: String? = null,
    val imdbId: String? = null,
    val fanartPath: String? = null,
    val logoPath: String? = null,
    val posterPath: String? = null,
    val releasedDate: LocalDate? = null,
    val youtubeTrailerKey: String? = null,
    val runtimeMinutes: Int? = null,
    val genres: List<String> = emptyList(),
    val director: String? = null,
    val overview: String? = null,
    val originalLanguage: String? = null,
    val country: String? = null,
    val certification: String? = null,
    val tmdbId: Long? = null,
)

data class SimklRecommendedMovie(
    val simklId: Long,
    val slug: String? = null,
    val title: String,
    val year: Int? = null,
    val fanartPath: String? = null,
    val logoPath: String? = null,
)
