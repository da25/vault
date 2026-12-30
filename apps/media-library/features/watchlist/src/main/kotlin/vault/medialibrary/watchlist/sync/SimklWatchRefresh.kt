package vault.medialibrary.watchlist.sync

import com.google.common.util.concurrent.Striped
import org.springframework.stereotype.Service
import vault.medialibrary.simkl.SimklUnauthorizedException
import vault.medialibrary.simkl.SimklUpstreamException
import vault.medialibrary.simkl.sync.SimklSyncClient
import vault.medialibrary.watchlist.WatchlistProperties
import java.time.Clock
import java.time.OffsetDateTime
import java.util.UUID
import kotlin.concurrent.withLock

@Service
class SimklWatchRefresh(
    private val settings: WatchlistProperties,
    private val client: SimklSyncClient,
    private val connections: SimklAccountAccess,
    private val repository: WatchStatusRepository,
    private val publisher: SimklWatchPublisher,
    private val clock: Clock,
) {
    private val accountLocks = Striped.lock(256)

    fun refresh(userId: UUID, force: Boolean = false): ActiveSimklConnection? {
        val active = connections.getValidConnection(userId) ?: return null
        try {
            ensureSynced(active, force)
            return active
        } catch (_: SimklUnauthorizedException) {
            val refreshed = connections.getValidConnection(userId, rejected = active) ?: return null
            return try {
                ensureSynced(refreshed, force)
                refreshed
            } catch (_: SimklUnauthorizedException) {
                connections.markReauthorizationRequired(userId, refreshed)
                null
            }
        }
    }

    private fun ensureSynced(active: ActiveSimklConnection, force: Boolean) {
        val accountId = active.connectionId
        val creds = active.credentials

        val lock = accountLocks.get(accountId)
        lock.withLock {
            val current = repository.getSyncState(accountId)
            if (!force && isFresh(current?.lastCheckedAt)) {
                return
            }

            val activities = client.fetchActivities(creds)
            val previous = current?.activity
            val change = activities.changesSince(previous)
            val items = when (change) {
                MovieChanges.INITIAL -> client.fetchMovies(creds)
                MovieChanges.STATUSES, MovieChanges.BOTH -> client.fetchMovies(creds, previous?.all)
                MovieChanges.REMOVALS, MovieChanges.NONE -> emptyList()
            }
            // Only a complete inventory can authorize deletions. A delta never can.
            val membership = when (change) {
                MovieChanges.INITIAL -> items.mapTo(mutableSetOf()) { it.simklId }
                MovieChanges.REMOVALS, MovieChanges.BOTH -> client.trackedMovieIds(creds)
                MovieChanges.STATUSES, MovieChanges.NONE -> null
            }
            if (membership != null && items.any { it.simklId !in membership }) {
                throw SimklUpstreamException("Inconsistent Simkl membership", retryable = true)
            }
            publisher.publish(
                accountId = accountId,
                generation = active.authorizationGeneration,
                current = current,
                activities = activities,
                items = items,
                membership = membership,
                changed = change != MovieChanges.NONE,
            )
        }
    }

    fun isFresh(checkedAt: OffsetDateTime?): Boolean =
        checkedAt != null && clock.instant().isBefore(checkedAt.toInstant().plus(settings.activitiesCheckInterval))
}
