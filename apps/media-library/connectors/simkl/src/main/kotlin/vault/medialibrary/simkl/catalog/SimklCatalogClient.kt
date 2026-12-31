package vault.medialibrary.simkl.catalog

import org.springframework.stereotype.Service
import org.springframework.web.client.HttpClientErrorException
import vault.medialibrary.simkl.SimklUpstreamException
import vault.medialibrary.simkl.artworkPath
import vault.medialibrary.simkl.http.simklRequest
import vault.medialibrary.simkl.parseTmdbIdOrNull
import java.time.Clock
import java.time.LocalDate

@Service
class SimklCatalogClient internal constructor(
    private val catalogApi: SimklCatalogApi,
    private val clock: Clock,
) {
    fun fetchMovieDetail(simklId: Long): SimklMovieDetail? {
        val dto = try {
            simklRequest(clock) { catalogApi.movie(simklId) }
        } catch (_: HttpClientErrorException.NotFound) {
            return null
        } ?: return null
        if (dto.ids.simkl != simklId) {
            throw SimklUpstreamException("Mismatched Simkl movie details")
        }
        val bestTrailer = dto.trailers
            .orEmpty()
            .filterNot { it.youtube.isNullOrBlank() }
            .minByOrNull {
                when (it.type?.lowercase()) {
                    "trailer" -> 0
                    "teaser" -> 1
                    else -> 2
                }
            }?.youtube
        return SimklMovieDetail(
            simklId = simklId,
            title = dto.title,
            year = dto.year,
            recommendations = mapRelatedMovies(dto.usersRecommendations),
            similar = mapRelatedMovies(dto.similar),
            slug = dto.ids.slug?.takeIf { it.isNotBlank() },
            imdbId = dto.ids.imdb?.takeIf { it.isNotBlank() },
            fanartPath = artworkPath(dto.fanart),
            logoPath = artworkPath(dto.logo),
            posterPath = artworkPath(dto.poster),
            releasedDate = parseLocalDateOrNull(dto.released),
            youtubeTrailerKey = bestTrailer,
            runtimeMinutes = dto.runtime?.takeIf { it > 0 },
            genres = dto.genres.orEmpty().filter { it.isNotBlank() },
            director = dto.director?.takeIf { it.isNotBlank() },
            overview = dto.overview?.takeIf { it.isNotBlank() },
            originalLanguage = dto.originalLanguage?.takeIf { it.isNotBlank() },
            country = dto.country?.takeIf { it.isNotBlank() },
            certification = dto.certification?.takeIf { it.isNotBlank() },
            tmdbId = parseTmdbIdOrNull(dto.ids.tmdb),
        )
    }

    private fun mapRelatedMovies(items: List<SimklMovieDetailDto.RecommendationDto>?): List<SimklRecommendedMovie> =
        items.orEmpty().mapNotNull { rec ->
            val recId = rec.ids?.simkl?.takeIf { it > 0L } ?: return@mapNotNull null
            val recTitle = rec.title?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            SimklRecommendedMovie(
                simklId = recId,
                slug = rec.ids.slug?.takeIf { it.isNotBlank() },
                title = recTitle,
                year = rec.year,
                fanartPath = artworkPath(rec.fanart),
                logoPath = artworkPath(rec.logo),
            )
        }

    private fun parseLocalDateOrNull(raw: String?): LocalDate? = raw
        ?.trim()
        ?.take(10)
        ?.takeIf { it.length == 10 }
        ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
}
