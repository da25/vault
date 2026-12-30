package vault.medialibrary.watchlist.simkl

import org.springframework.stereotype.Service
import vault.medialibrary.connection.ConnectionReauthorizationRequiredException
import vault.medialibrary.library.LibraryMovieNotFoundException
import vault.medialibrary.library.WatchStatus
import vault.medialibrary.library.query.LibraryQueries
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
import java.time.OffsetDateTime
import java.util.UUID

@Service
class WatchStatusWriter(
    private val accounts: SimklAccountAccess,
    private val media: LibraryQueries,
    private val repository: WatchStatusRepository,
    private val writes: SimklWrites,
    private val clock: Clock,
) {
    private fun ids(movieId: UUID): SimklMovieIds {
        val ids = media.findExternalIds(movieId) ?: throw LibraryMovieNotFoundException()
        return SimklMovieIds(ids.simklId, ids.imdbId, ids.tmdbId).takeIf { it.hasAny() }
            ?: throw LibraryMovieNotFoundException()
    }

    fun checkin(userId: UUID, movieId: UUID) {
        val active = accounts.getValidConnection(userId) ?: return
        val movie = ids(movieId)
        authorized(userId, active) { writes.checkinMovie(it, movie) }
    }

    fun updateMovieStatus(userId: UUID, movieId: UUID, status: WatchStatus) {
        val active = accounts.getValidConnection(userId) ?: throw ConnectionReauthorizationRequiredException()
        val movie = ids(movieId)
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
