package vault.medialibrary.simkl

import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.client.HttpClientErrorException
import java.time.OffsetDateTime

/**
 * Typed Simkl API facade backed by Spring Boot 4.2 declarative HTTP Service Clients:
 * - `SimklUsersApi` & `SimklSyncApi` on the rate-limited `simkl-authed` group
 * - `SimklCatalogApi` on the unauthenticated, Cloudflare-cached `simkl-public` group
 */
@Service
class SimklClient(
    private val usersApi: SimklUsersApi,
    private val syncApi: SimklSyncApi,
    private val catalogApi: SimklCatalogApi,
) {
    /** Fetches the authenticated Simkl user's canonical account ID and display name. */
    fun fetchUserProfile(accessToken: String): SimklUserProfile {
        val dto =
            callAuthorized { usersApi.settings(bearer(accessToken)) }
                ?: throw SimklUpstreamException("Empty response from Simkl /users/settings")
        val accountId =
            dto.account.id.takeIf { it.isNotBlank() }
                ?: throw SimklUpstreamException("Simkl /users/settings did not include account.id")
        return SimklUserProfile(
            accountId = accountId,
            displayName = dto.user.name?.takeIf { it.isNotBlank() },
        )
    }

    /** Returns the top-level `all` and `movies.plantowatch` timestamps from `GET /sync/activities`. */
    fun fetchActivities(creds: SimklCredentials): SimklActivities? {
        val dto = callAuthorized { syncApi.activities(bearer(creds.accessToken)) } ?: return null
        val planToWatch =
            dto.movies.planToWatch?.takeIf { it.isNotBlank() }
                ?: dto.movies.all?.takeIf { it.isNotBlank() }
        return SimklActivities(
            all = dto.all?.takeIf { it.isNotBlank() },
            moviesPlanToWatch = planToWatch,
        )
    }

    /**
     * Pulls the user's movies Plan to Watch list from `GET /sync/all-items/movies/plantowatch`.
     * Pass `dateFrom` (the saved top-level `all` timestamp) on incremental syncs so Simkl returns only the delta.
     */
    fun fetchPlanToWatchMovies(creds: SimklCredentials, dateFrom: String? = null): List<SimklWatchlistItem> {
        val normalizedDateFrom = dateFrom?.takeIf { it.isNotBlank() }
        val dto =
            callAuthorized {
                syncApi.planToWatchMovies(bearer(creds.accessToken), dateFrom = normalizedDateFrom)
            } ?: return emptyList()
        return dto.movies.orEmpty().mapNotNull { entry ->
            val movie = entry.movie
            if (movie.ids.simkl <= 0L || movie.title.isBlank()) {
                return@mapNotNull null
            }
            val addedAt =
                entry.addedToWatchlistAt?.takeIf { it.isNotBlank() }?.let {
                    runCatching { OffsetDateTime.parse(it) }.getOrNull()
                }
            SimklWatchlistItem(
                simklId = movie.ids.simkl,
                slug = movie.ids.slug?.takeIf { it.isNotBlank() },
                imdbId = movie.ids.imdb?.takeIf { it.isNotBlank() },
                title = movie.title,
                year = movie.year,
                posterPath = movie.poster?.takeIf { it.isNotBlank() },
                addedAt = addedAt,
                tmdbId = parseTmdbId(movie.ids.tmdb),
            )
        }
    }

    /**
     * Pulls only `ids.simkl` for the user's movies Plan to Watch list (`extended=simkl_ids_only`, up to 60,000 IDs)
     * so deletions/completions made on Simkl can be reconciled cheaply without downloading full metadata.
     */
    fun fetchPlanToWatchSimklIds(creds: SimklCredentials): Set<Long> {
        val dto =
            callAuthorized { syncApi.planToWatchMovieIds(bearer(creds.accessToken)) }
                ?: return emptySet()
        return dto.movies
            .orEmpty()
            .mapNotNull {
                it.movie.ids.simkl
                    .takeIf { id -> id > 0L }
            }.toSet()
    }

    /**
     * Fetches Cloudflare edge-cached movie details from `GET /movies/{id}`.
     * Uses `SimklCatalogApi` (`simkl-public`), which never carries an `Authorization` header.
     */
    fun fetchMovieDetail(simklId: Long): SimklMovieDetail? {
        val dto =
            try {
                catalogApi.movie(simklId)
            } catch (ex: HttpClientErrorException) {
                when (ex.statusCode) {
                    HttpStatus.NOT_FOUND -> return null

                    HttpStatus.TOO_MANY_REQUESTS -> {
                        val retryAfter = ex.responseHeaders?.getFirst(HttpHeaders.RETRY_AFTER)?.toLongOrNull()
                        throw SimklRateLimitException("Simkl rate limit reached; retry shortly", retryAfter)
                    }

                    else -> throw ex
                }
            } ?: return null
        val trailers =
            dto.trailers.orEmpty().mapNotNull { t ->
                val yt = t.youtube?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                yt to t.type.orEmpty().lowercase()
            }
        val bestTrailer =
            trailers.firstOrNull { it.second == "trailer" }?.first
                ?: trailers.firstOrNull { it.second == "teaser" }?.first
                ?: trailers.firstOrNull()?.first
        return SimklMovieDetail(
            simklId = simklId,
            slug = dto.ids.slug?.takeIf { it.isNotBlank() },
            imdbId = dto.ids.imdb?.takeIf { it.isNotBlank() },
            fanartPath = dto.fanart?.takeIf { it.isNotBlank() },
            logoPath = dto.logo?.takeIf { it.isNotBlank() },
            posterPath = dto.poster?.takeIf { it.isNotBlank() },
            youtubeTrailerKey = bestTrailer,
            rating = dto.ratings?.imdb?.rating ?: dto.ratings?.simkl?.rating,
            runtimeMinutes = dto.runtime,
            genres = dto.genres.orEmpty().filter { it.isNotBlank() },
            director = dto.director?.takeIf { it.isNotBlank() },
            tmdbId = parseTmdbId(dto.ids.tmdb),
        )
    }

    private fun parseTmdbId(raw: String?): Long? = raw?.trim()?.toLongOrNull()?.takeIf { it > 0L }

    private inline fun <T> callAuthorized(block: () -> T): T = try {
        block()
    } catch (ex: HttpClientErrorException) {
        when (ex.statusCode) {
            HttpStatus.UNAUTHORIZED -> throw SimklUnauthorizedException()

            HttpStatus.TOO_MANY_REQUESTS -> {
                val retryAfter = ex.responseHeaders?.getFirst(HttpHeaders.RETRY_AFTER)?.toLongOrNull()
                throw SimklRateLimitException("Simkl rate limit reached; retry shortly", retryAfter)
            }

            else -> throw ex
        }
    }

    private fun bearer(accessToken: String): String = "Bearer $accessToken"
}
