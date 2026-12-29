package vault.medialibrary.simkl

import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.client.HttpClientErrorException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

private val SIMKL_MOVIE_PATH_REGEX = Regex("/movies/(\\d+)")
private const val SIMKL_WRITE_RATE_LIMIT_MARKER = "RATE_LIMIT"
private const val PLAN_TO_WATCH_LIST = "plantowatch"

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
    private val settings: SimklSettings = SimklSettings(),
    private val clock: Clock = Clock.systemUTC(),
) {
    private val writeLock = ReentrantLock()
    private var nextWriteAllowedAt: Instant = Instant.EPOCH

    @Volatile
    private var writeLockedUntil: Instant = Instant.EPOCH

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

    /** Adds a movie to the authenticated user's Simkl `plantowatch` list (`POST /sync/add-to-list`). */
    fun addMovieToWatchlist(creds: SimklCredentials, ids: SimklMovieIds) {
        val dto = toWriteIds(ids)
        callAuthorizedWrite {
            syncApi.addToList(
                bearer(creds.accessToken),
                SimklAddToListRequest(movies = listOf(SimklAddToListRequest.EntryDto(PLAN_TO_WATCH_LIST, dto))),
            )
        }
    }

    /** Marks a movie as watched in Simkl history (`POST /sync/history`). */
    fun markMovieWatched(creds: SimklCredentials, ids: SimklMovieIds, watchedAt: OffsetDateTime) {
        val dto = toWriteIds(ids)
        val formatted = DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(watchedAt)
        callAuthorizedWrite {
            syncApi.addToHistory(
                bearer(creds.accessToken),
                SimklHistoryRequest(movies = listOf(SimklHistoryRequest.EntryDto(dto, formatted))),
            )
        }
    }

    /** Removes a movie from Simkl watchlist and watched history (`POST /sync/history/remove`). */
    fun removeMovieFromLists(creds: SimklCredentials, ids: SimklMovieIds) {
        val dto = toWriteIds(ids)
        callAuthorizedWrite {
            syncApi.removeFromHistory(
                bearer(creds.accessToken),
                SimklHistoryRequest(movies = listOf(SimklHistoryRequest.EntryDto(dto))),
            )
        }
    }

    /** Records an active movie check-in (`POST /scrobble/checkin`). */
    fun checkinMovie(creds: SimklCredentials, ids: SimklMovieIds) {
        val dto = toWriteIds(ids)
        callAuthorizedWrite {
            syncApi.checkin(
                bearer(creds.accessToken),
                SimklCheckinRequest(movie = SimklCheckinRequest.MovieDto(dto)),
            )
        }
    }

    private fun toWriteIds(ids: SimklMovieIds): SimklWriteIdsDto {
        require(ids.hasAny()) { "At least one external ID is required for Simkl writes" }
        return SimklWriteIdsDto(
            simkl = ids.simklId?.takeIf { it > 0L },
            imdb = ids.imdbId?.takeIf { it.isNotBlank() },
            tmdb = ids.tmdbId?.takeIf { it > 0L },
        )
    }

    private inline fun <T> callAuthorizedWrite(block: () -> T): T {
        awaitWriteSlot()
        return try {
            block()
        } catch (ex: HttpClientErrorException) {
            when (ex.statusCode) {
                HttpStatus.UNAUTHORIZED -> throw SimklUnauthorizedException()

                HttpStatus.FORBIDDEN -> throw SimklInsufficientScopeException()

                HttpStatus.BAD_REQUEST -> {
                    val body = ex.responseBodyAsString
                    if (body.contains(SIMKL_WRITE_RATE_LIMIT_MARKER, ignoreCase = true)) {
                        val lockoutSeconds = settings.writeLockoutDuration.seconds.coerceAtLeast(1L)
                        writeLockedUntil = clock.instant().plus(settings.writeLockoutDuration)
                        throw SimklRateLimitException(
                            "Simkl write rate limit reached; retry in ${lockoutSeconds}s",
                            lockoutSeconds,
                        )
                    }
                    throw ex
                }

                HttpStatus.TOO_MANY_REQUESTS -> {
                    val retryAfter = ex.responseHeaders?.getFirst(HttpHeaders.RETRY_AFTER)?.toLongOrNull()
                    throw SimklRateLimitException("Simkl rate limit reached; retry shortly", retryAfter)
                }

                else -> throw ex
            }
        }
    }

    private fun awaitWriteSlot() {
        val now = clock.instant()
        val lockedUntil = writeLockedUntil
        if (now.isBefore(lockedUntil)) {
            val remaining = Duration.between(now, lockedUntil).seconds.coerceAtLeast(1L)
            throw SimklRateLimitException("Simkl write rate limit active; retry in ${remaining}s", remaining)
        }
        val waitMillis =
            writeLock.withLock {
                val current = clock.instant()
                val scheduled =
                    if (current.isBefore(nextWriteAllowedAt)) {
                        nextWriteAllowedAt
                    } else {
                        current
                    }
                nextWriteAllowedAt = scheduled.plus(settings.writeInterval)
                Duration.between(current, scheduled).toMillis().coerceAtLeast(0L)
            }
        if (waitMillis > 0L) {
            try {
                Thread.sleep(waitMillis)
            } catch (ex: InterruptedException) {
                Thread.currentThread().interrupt()
                throw SimklRateLimitException("Interrupted waiting for Simkl write budget")
            }
        }
    }

    private fun bearer(accessToken: String): String = "Bearer $accessToken"
}
