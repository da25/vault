package vault.medialibrary.simkl.sync

import org.springframework.stereotype.Service
import org.springframework.web.client.HttpClientErrorException
import vault.medialibrary.simkl.SimklUpstreamException
import vault.medialibrary.simkl.artworkPath
import vault.medialibrary.simkl.http.simklError
import vault.medialibrary.simkl.http.simklRequest
import vault.medialibrary.simkl.parseTmdbIdOrNull
import java.time.Clock
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException

@Service
class SimklSyncClient internal constructor(
    private val syncApi: SimklSyncApi,
    private val clock: Clock,
) {
    fun fetchActivities(creds: SimklCredentials): SimklActivities {
        val dto = simklRequest(clock) { syncApi.activities(bearer(creds.accessToken)) }
            ?: throw SimklUpstreamException("Missing Simkl activity response")
        val movies = dto.movies
        val all = timestamp(dto.all)
        val movie = timestamp(movies.all)
        if (movie != null && (all == null || movie.isAfter(all))) {
            throw SimklUpstreamException("Inconsistent Simkl activity")
        }
        for (value in listOfNotNull(movies.planned, movies.completed, movies.dropped, movies.removed)) {
            if (movie == null || requireNotNull(timestamp(value)).isAfter(movie)) {
                throw SimklUpstreamException("Inconsistent Simkl movie activity")
            }
        }
        return SimklActivities(dto.all, movies.all, movies.planned, movies.completed, movies.dropped, movies.removed)
    }

    fun fetchMovies(creds: SimklCredentials, dateFrom: String? = null): List<SimklMovieListItem> {
        val auth = bearer(creds.accessToken)
        val movies = byStatus(creds) { status ->
            val dto = if (status == null) {
                syncApi.allMovies(auth, dateFrom)
            } else {
                syncApi.moviesByStatus(auth, status.code, dateFrom)
            }
            val entries = dto?.movies ?: throw SimklUpstreamException("Missing Simkl movies")
            entries.map { entry ->
                val item = toMovie(entry)
                if (status != null && item.status != status) {
                    throw SimklUpstreamException("Unexpected Simkl movie bucket")
                }
                item
            }
        }
        if (movies.mapTo(hashSetOf()) { it.simklId }.size != movies.size) {
            throw SimklUpstreamException("Duplicate Simkl movie")
        }
        return movies
    }

    fun trackedMovieIds(creds: SimklCredentials): Set<Long> {
        val auth = bearer(creds.accessToken)
        val ids = byStatus(creds) { status ->
            val dto = if (status == null) {
                syncApi.allMovieIds(auth)
            } else {
                syncApi.idsByStatus(auth, status.code)
            }
            dto?.movies?.map { it.movie.ids.simkl } ?: throw SimklUpstreamException("Missing Simkl membership")
        }
        val unique = ids.toSet()
        if (unique.size != ids.size || unique.any { it <= 0 }) {
            throw SimklUpstreamException("Invalid Simkl membership")
        }
        return unique
    }

    private fun <T> byStatus(creds: SimklCredentials, fetch: (SimklMovieStatus?) -> List<T>): List<T> = try {
        simklRequest(clock) { fetch(null) }
    } catch (ex: HttpClientErrorException.BadRequest) {
        if (ex.simklError() != "max_items") {
            throw ex
        }
        // A move between two buckets during the split could otherwise look like a deletion.
        val before = fetchActivities(creds).moviesAll
        val result = SimklMovieStatus.entries.flatMap { status ->
            try {
                simklRequest(clock) { fetch(status) }
            } catch (failure: HttpClientErrorException.BadRequest) {
                if (failure.simklError() == "max_items") {
                    throw SimklUpstreamException("Simkl movie list exceeds the per-status limit for " + status.code)
                }
                throw failure
            }
        }
        if (before != fetchActivities(creds).moviesAll) {
            throw SimklUpstreamException("Simkl movies changed during split import", retryable = true)
        }
        result
    }

    private fun toMovie(entry: SimklAllMoviesDto.EntryDto): SimklMovieListItem {
        val movie = entry.movie
        val status =
            SimklMovieStatus.entries.find { it.code == entry.status }
                ?: throw SimklUpstreamException("Unsupported Simkl movie status")
        if (movie.ids.simkl <= 0L || movie.title.isBlank()) {
            throw SimklUpstreamException("Invalid Simkl movie")
        }
        return SimklMovieListItem(
            simklId = movie.ids.simkl,
            status = status,
            slug = movie.ids.slug?.takeIf { it.isNotBlank() },
            imdbId = movie.ids.imdb?.takeIf { it.isNotBlank() },
            title = movie.title,
            year = movie.year,
            posterPath = artworkPath(movie.poster),
            addedAt = timestamp(entry.addedToWatchlistAt),
            watchedAt = timestamp(entry.lastWatchedAt),
            tmdbId = parseTmdbIdOrNull(movie.ids.tmdb),
        )
    }

    private fun timestamp(raw: String?): OffsetDateTime? = try {
        raw?.let(OffsetDateTime::parse)
    } catch (_: DateTimeParseException) {
        throw SimklUpstreamException("Invalid Simkl timestamp")
    }

    private fun bearer(accessToken: String): String = "Bearer $accessToken"
}
