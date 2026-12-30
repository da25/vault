package vault.medialibrary.simkl.sync

import org.springframework.stereotype.Service
import org.springframework.web.client.HttpClientErrorException
import vault.medialibrary.simkl.SimklProperties
import vault.medialibrary.simkl.SimklRateLimitException
import vault.medialibrary.simkl.SimklUpstreamException
import vault.medialibrary.simkl.http.simklRequest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

class SimklInsufficientScopeException : RuntimeException("Reconnect Simkl to enable writes")

data class SimklMovieIds(
    val simklId: Long? = null,
    val imdbId: String? = null,
    val tmdbId: Long? = null,
) {
    fun hasAny(): Boolean =
        (simklId != null && simklId > 0L) || !imdbId.isNullOrBlank() || (tmdbId != null && tmdbId > 0L)
}

private const val SIMKL_WRITE_RATE_LIMIT_MARKER = "RATE_LIMIT"
private const val PLAN_TO_WATCH_LIST = "plantowatch"

@Service
class SimklWrites internal constructor(
    private val syncApi: SimklWriteApi,
    private val settings: SimklProperties,
    private val clock: Clock,
) {
    private val writeLock = ReentrantLock()
    private var nextWriteAllowedAt: Instant = Instant.EPOCH

    @Volatile
    private var writeLockedUntil: Instant = Instant.EPOCH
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

    private fun callAuthorizedWrite(block: () -> String?) {
        awaitWriteSlot()
        try {
            simklRequest(clock, block)
        } catch (_: HttpClientErrorException.Forbidden) {
            throw SimklInsufficientScopeException()
        } catch (ex: HttpClientErrorException) {
            if (ex.statusCode.value() == 400 &&
                ex.responseBodyAsString.contains(SIMKL_WRITE_RATE_LIMIT_MARKER, ignoreCase = true)
            ) {
                writeLockedUntil = clock.instant().plus(settings.writeLockoutDuration)
                throw SimklRateLimitException("Simkl write rate limit reached", settings.writeLockoutDuration.seconds)
            }
            throw SimklUpstreamException("Simkl rejected the movie update")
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
