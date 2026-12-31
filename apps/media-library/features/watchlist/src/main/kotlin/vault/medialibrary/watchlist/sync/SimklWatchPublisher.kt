package vault.medialibrary.watchlist.sync

import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import vault.medialibrary.catalog.MetadataSource
import vault.medialibrary.catalog.MovieCatalog
import vault.medialibrary.catalog.MovieContribution
import vault.medialibrary.catalog.metadata.MovieMetadata
import vault.medialibrary.library.WatchStatus
import vault.medialibrary.simkl.sync.SimklActivities
import vault.medialibrary.simkl.sync.SimklMovieListItem
import vault.medialibrary.simkl.sync.SimklMovieStatus
import vault.medialibrary.watchlist.simkl.SimklMovieUrls
import vault.medialibrary.watchlist.simkl.simklMovieIdentifiers
import java.time.Clock
import java.time.ZoneOffset
import java.util.UUID

private val logger = KotlinLogging.logger {}

/** Commit catalog changes, watch statuses and the provider checkpoint together, after all remote reads. */
@Service
class SimklWatchPublisher(
    private val repository: WatchStatusRepository,
    private val movieCatalog: MovieCatalog,
    private val clock: Clock,
) {
    @Transactional
    fun publish(
        accountId: UUID,
        generation: UUID,
        current: WatchStatusSyncState?,
        activities: SimklActivities,
        items: List<SimklMovieListItem>,
        membership: Set<Long>?,
        changed: Boolean,
    ) {
        val checkedAt = clock.instant().atOffset(ZoneOffset.UTC)
        if (!repository.lockForPublication(accountId, generation, current)) {
            return
        }
        if (current?.activity == activities) {
            repository.touchCheckedAt(accountId, checkedAt)
            return
        }
        val resolved = if (items.isEmpty()) {
            emptyList()
        } else {
            movieCatalog.contributeBatch(items.map(::contribution))
        }
        val statuses = items.zip(resolved).mapNotNull { (item, movieId) ->
            movieId?.let { watchStatus(item, it) }
        }
        if (statuses.isNotEmpty()) {
            repository.upsertWatchStatuses(accountId, statuses)
        }
        if (statuses.size != items.size) {
            // Record the check for throttling, but replay this delta on the next refresh.
            repository.touchCheckedAt(accountId, checkedAt, changed = statuses.isNotEmpty())
            logger.warn {
                "Deferred watchlist reconciliation for ${items.size - statuses.size} conflicting movies"
            }
            return
        }
        membership?.let { repository.retainOnlySimklIds(accountId, it) }
        repository.saveSyncState(accountId, activities, checkedAt, changed = changed)
    }

    private fun contribution(item: SimklMovieListItem) = MovieContribution(
        source = MetadataSource.SIMKL_LIST,
        identifiers = simklMovieIdentifiers(item.simklId, item.tmdbId, item.imdbId),
        metadata = MovieMetadata(
            title = item.title,
            year = item.year,
            posterUrl = SimklMovieUrls.poster(item.posterPath),
        ),
        simklSlug = item.slug,
    )

    private fun watchStatus(item: SimklMovieListItem, mediaId: UUID): WatchStatusUpsert = WatchStatusUpsert(
        mediaId = mediaId,
        status = when (item.status) {
            SimklMovieStatus.PLAN_TO_WATCH -> WatchStatus.PLAN_TO_WATCH
            SimklMovieStatus.COMPLETED -> WatchStatus.WATCHED
            SimklMovieStatus.DROPPED -> WatchStatus.DROPPED
        },
        addedAt = item.addedAt,
        watchedAt = item.watchedAt,
    )
}
