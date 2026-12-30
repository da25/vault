package vault.medialibrary.watchlist.simkl

import com.google.common.cache.CacheBuilder
import com.google.common.util.concurrent.Striped
import org.springframework.stereotype.Service
import vault.medialibrary.connection.ConnectionReauthorizationRequiredException
import vault.medialibrary.library.LibraryMovieNotFoundException
import vault.medialibrary.library.WatchStatus
import vault.medialibrary.library.query.LibraryQueries
import vault.medialibrary.simkl.SimklRateLimitException
import vault.medialibrary.simkl.SimklUnauthorizedException
import vault.medialibrary.simkl.sync.SimklCredentials
import vault.medialibrary.simkl.sync.SimklInsufficientScopeException
import vault.medialibrary.simkl.sync.SimklMovieIds
import vault.medialibrary.simkl.sync.SimklWrites
import vault.medialibrary.watchlist.sync.ActiveSimklConnection
import vault.medialibrary.watchlist.sync.SimklAccountAccess
import vault.medialibrary.watchlist.sync.WatchStatusRepository
import vault.medialibrary.watchlist.sync.WatchStatusUpsert
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID
import kotlin.concurrent.withLock

@Service
class WatchStatusWriter(
    private val accounts: SimklAccountAccess,
    private val media: LibraryQueries,
    private val repository: WatchStatusRepository,
    private val writes: SimklWrites,
    private val clock: Clock,
) {
    private val writeLocks = Striped.lock(256)
    private val retryAt = CacheBuilder.newBuilder().expireAfterWrite(Duration.ofHours(25)).build<UUID, Instant>()

    // Serialize the provider call and its local publication. An account cooldown never blocks another account.
    private fun writeFor(active: ActiveSimklConnection, action: () -> Unit) {
        val id = active.connectionId
        writeLocks.get(id).withLock {
            retryAt.getIfPresent(id)?.let { until ->
                val now = clock.instant()
                if (until.isAfter(now)) {
                    val seconds = Duration.between(now, until).plusNanos(999_999_999).seconds
                    throw SimklRateLimitException("Simkl write temporarily unavailable", seconds)
                }
            }
            try {
                action()
            } catch (error: SimklRateLimitException) {
                error.retryAfterSeconds?.let { retryAt.put(id, clock.instant().plusSeconds(it)) }
                throw error
            }
        }
    }

    private fun ids(movieId: UUID): SimklMovieIds {
        val ids = media.findExternalIds(movieId) ?: throw LibraryMovieNotFoundException()
        return SimklMovieIds(ids.simklId, ids.imdbId, ids.tmdbId).takeIf { it.hasAny() }
            ?: throw LibraryMovieNotFoundException()
    }

    fun checkin(userId: UUID, movieId: UUID) {
        val active = accounts.getValidConnection(userId)?.takeIf { it.canWrite } ?: return
        val movie = ids(movieId)
        writeFor(active) {
            authorized(userId, active) { writes.checkinMovie(it, movie) }
        }
    }

    fun updateMovieStatus(userId: UUID, movieId: UUID, status: WatchStatus) {
        val active = accounts.getValidConnection(userId) ?: throw ConnectionReauthorizationRequiredException()
        val movie = ids(movieId)
        writeFor(active) {
            val now = OffsetDateTime.now(clock)
            authorized(userId, active) { credentials ->
                when (status) {
                    WatchStatus.PLAN_TO_WATCH -> writes.addMovieToWatchlist(credentials, movie)
                    WatchStatus.WATCHED -> writes.markMovieWatched(credentials, movie, now)
                    WatchStatus.NONE -> writes.removeMovieFromLists(credentials, movie)
                    WatchStatus.DROPPED -> error("Unsupported watch status")
                }
            }
            val item = WatchStatusUpsert(movieId, status, now, now.takeIf { status == WatchStatus.WATCHED })
            if (!repository.publishWrite(active, item)) {
                throw ConnectionReauthorizationRequiredException()
            }
        }
    }

    private fun authorized(userId: UUID, active: ActiveSimklConnection, write: (SimklCredentials) -> Unit) {
        var current = active
        try {
            try {
                write(active.credentials)
            } catch (_: SimklUnauthorizedException) {
                current = accounts.getValidConnection(userId, active)?.takeIf {
                    it.connectionId == active.connectionId &&
                        it.authorizationGeneration == active.authorizationGeneration
                } ?: throw ConnectionReauthorizationRequiredException()
                write(current.credentials)
            }
        } catch (_: SimklInsufficientScopeException) {
            accounts.markReauthorizationRequired(userId, current)
            throw ConnectionReauthorizationRequiredException()
        } catch (_: SimklUnauthorizedException) {
            accounts.markReauthorizationRequired(userId, current)
            throw ConnectionReauthorizationRequiredException()
        }
    }
}
