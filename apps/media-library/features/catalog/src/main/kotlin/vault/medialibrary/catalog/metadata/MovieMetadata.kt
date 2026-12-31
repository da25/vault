package vault.medialibrary.catalog.metadata

import vault.medialibrary.catalog.MetadataSource
import java.time.LocalDate

/** A normalized source snapshot. Omitted and empty fields never erase a known value. */
data class MovieMetadata(
    val title: String? = null,
    val year: Int? = null,
    val releasedDate: LocalDate? = null,
    val runtimeMinutes: Int? = null,
    val director: String? = null,
    val genres: List<String>? = null,
    val overview: String? = null,
    val originalLanguage: String? = null,
    val country: String? = null,
    val certification: String? = null,
    val backdropUrl: String? = null,
    val posterUrl: String? = null,
    val logoUrl: String? = null,
    val youtubeTrailerKey: String? = null,
) {
    internal fun withFallback(other: MovieMetadata) = MovieMetadata(
        title = title.present() ?: other.title,
        year = year ?: other.year,
        releasedDate = releasedDate ?: other.releasedDate,
        runtimeMinutes = runtimeMinutes?.takeIf { it > 0 } ?: other.runtimeMinutes,
        director = director.present() ?: other.director,
        genres = genres?.filter(String::isNotBlank)?.ifEmpty { null } ?: other.genres,
        overview = overview.present() ?: other.overview,
        originalLanguage = originalLanguage.present() ?: other.originalLanguage,
        country = country.present() ?: other.country,
        certification = certification.present() ?: other.certification,
        backdropUrl = backdropUrl.present() ?: other.backdropUrl,
        posterUrl = posterUrl.present() ?: other.posterUrl,
        logoUrl = logoUrl.present() ?: other.logoUrl,
        youtubeTrailerKey = youtubeTrailerKey.present() ?: other.youtubeTrailerKey,
    )
}

private fun String?.present() = this?.trim()?.takeIf(String::isNotEmpty)

// A list response is less complete than a detail response.
internal fun resolveMetadata(sources: Map<String, MovieMetadata>): MovieMetadata {
    val fallback = sources["legacy"] ?: MovieMetadata()
    val list = sources[MetadataSource.SIMKL_LIST.code]?.withFallback(fallback) ?: fallback
    val details = sources[MetadataSource.SIMKL.code]?.withFallback(list) ?: list
    val resolved = sources[MetadataSource.TMDB.code]?.withFallback(details) ?: details
    return resolved
}
