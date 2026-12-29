package vault.medialibrary.simkl

import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.client.HttpClientErrorException
import java.time.LocalDate
import java.time.OffsetDateTime

private val SIMKL_MOVIE_PATH_REGEX = Regex("/movies/(\\d+)")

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
    /**
     * Resolves a TMDB movie ID to a Simkl movie ID using Simkl's unauthenticated, Cloudflare-cached
     * `GET /redirect?to=simkl&type=movie&tmdb={id}` endpoint (`301` `Location` header, no JSON body).
     * Relies on `spring.http.clients.redirects: dont-follow` so the redirect is never followed.
     */
    fun resolveSimklIdByTmdb(tmdbId: Long): Long? = resolveRedirect { catalogApi.redirectByTmdb(tmdbId) }

    fun resolveSimklIdByImdb(imdbId: String): Long? = resolveRedirect { catalogApi.redirectByImdb(imdbId) }

    private inline fun resolveRedirect(call: () -> org.springframework.http.ResponseEntity<Void>): Long? {
        val response =
            try {
                call()
            } catch (ex: HttpClientErrorException) {
                when (ex.statusCode) {
                    HttpStatus.NOT_FOUND -> return null

                    HttpStatus.TOO_MANY_REQUESTS -> {
                        val retryAfter = ex.responseHeaders?.getFirst(HttpHeaders.RETRY_AFTER)?.toLongOrNull()
                        throw SimklRateLimitException("Simkl rate limit reached; retry shortly", retryAfter)
                    }

                    else -> throw ex
                }
            }
        val path = response.headers.location?.path ?: return null
        return SIMKL_MOVIE_PATH_REGEX
            .find(path)
            ?.groupValues
            ?.getOrNull(1)
            ?.toLongOrNull()
            ?.takeIf { it > 0L }
    }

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

    /** Returns the top-level `all` and `movies.all` timestamps from `GET /sync/activities`. */
    fun fetchActivities(creds: SimklCredentials): SimklActivities? {
        val dto = callAuthorized { syncApi.activities(bearer(creds.accessToken)) } ?: return null
        val moviesAll =
            dto.movies.all?.takeIf { it.isNotBlank() }
                ?: dto.movies.planToWatch?.takeIf { it.isNotBlank() }
                ?: dto.movies.completed?.takeIf { it.isNotBlank() }
        return SimklActivities(
            all = dto.all?.takeIf { it.isNotBlank() },
            moviesAll = moviesAll,
        )
    }

    /**
     * Pulls all tracked movies (`plantowatch`, `completed`, `dropped`) from `GET /sync/all-items/movies`.
     * Pass `dateFrom` (the saved top-level `all` timestamp) on incremental syncs so Simkl returns only the delta.
     */
    fun fetchAllMovies(creds: SimklCredentials, dateFrom: String? = null): List<SimklMovieListItem> {
        val normalizedDateFrom = dateFrom?.takeIf { it.isNotBlank() }
        val dto =
            callAuthorized {
                syncApi.allMovies(bearer(creds.accessToken), dateFrom = normalizedDateFrom)
            } ?: return emptyList()
        return dto.movies.orEmpty().mapNotNull { entry ->
            val movie = entry.movie
            val status = parseStatus(entry.status) ?: return@mapNotNull null
            if (movie.ids.simkl <= 0L || movie.title.isBlank()) {
                return@mapNotNull null
            }
            SimklMovieListItem(
                simklId = movie.ids.simkl,
                status = status,
                slug = movie.ids.slug?.takeIf { it.isNotBlank() },
                imdbId = movie.ids.imdb?.takeIf { it.isNotBlank() },
                title = movie.title,
                year = movie.year,
                posterPath = movie.poster?.takeIf { it.isNotBlank() },
                addedAt = parseTimestamp(entry.addedToWatchlistAt),
                watchedAt = parseTimestamp(entry.lastWatchedAt),
                tmdbId = parseTmdbId(movie.ids.tmdb),
            )
        }
    }

    /**
     * Pulls only `ids.simkl` across all tracked movies (`extended=simkl_ids_only`, up to 60,000 IDs)
     * so removals made on Simkl can be reconciled cheaply without downloading full metadata.
     */
    fun fetchAllMovieSimklIds(creds: SimklCredentials): Set<Long> {
        val dto =
            callAuthorized { syncApi.allMovieIds(bearer(creds.accessToken)) }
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
        val recommendations = mapRelatedMovies(dto.usersRecommendations)
        val similar = mapRelatedMovies(dto.similar)
        return SimklMovieDetail(
            simklId = simklId,
            title = dto.title?.takeIf { it.isNotBlank() },
            year = dto.year,
            slug = dto.ids.slug?.takeIf { it.isNotBlank() },
            imdbId = dto.ids.imdb?.takeIf { it.isNotBlank() },
            fanartPath = dto.fanart?.takeIf { it.isNotBlank() },
            logoPath = dto.logo?.takeIf { it.isNotBlank() },
            posterPath = dto.poster?.takeIf { it.isNotBlank() },
            releasedDate = parseLocalDate(dto.released),
            youtubeTrailerKey = bestTrailer,
            runtimeMinutes = dto.runtime?.takeIf { it > 0 },
            genres = dto.genres.orEmpty().filter { it.isNotBlank() },
            director = dto.director?.takeIf { it.isNotBlank() },
            overview = dto.overview?.takeIf { it.isNotBlank() },
            originalLanguage = dto.originalLanguage?.takeIf { it.isNotBlank() },
            country = dto.country?.takeIf { it.isNotBlank() },
            certification = dto.certification?.takeIf { it.isNotBlank() },
            tmdbId = parseTmdbId(dto.ids.tmdb),
            recommendations = recommendations,
            similar = similar,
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
                fanartPath = rec.fanart?.takeIf { it.isNotBlank() },
                logoPath = rec.logo?.takeIf { it.isNotBlank() },
            )
        }

    private fun parseStatus(raw: String?): SimklMovieStatus? = when (raw?.trim()?.lowercase()) {
        "plantowatch" -> SimklMovieStatus.PLAN_TO_WATCH
        "completed" -> SimklMovieStatus.WATCHED
        "dropped" -> SimklMovieStatus.DROPPED
        else -> null
    }

    private fun parseTimestamp(raw: String?): OffsetDateTime? =
        raw?.takeIf { it.isNotBlank() }?.let { runCatching { OffsetDateTime.parse(it) }.getOrNull() }

    private fun parseLocalDate(raw: String?): LocalDate? = raw
        ?.trim()
        ?.take(10)
        ?.takeIf { it.length == 10 }
        ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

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
