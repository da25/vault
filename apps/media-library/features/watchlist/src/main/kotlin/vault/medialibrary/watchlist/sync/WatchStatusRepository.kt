package vault.medialibrary.watchlist.sync

import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import vault.medialibrary.catalog.identity.MovieIdNamespace
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.jooq.tables.references.LINKED_ACCOUNT
import vault.medialibrary.jooq.tables.references.MEDIA_EXTERNAL_ID
import vault.medialibrary.jooq.tables.references.WATCH_STATUS
import vault.medialibrary.jooq.tables.references.WATCH_STATUS_SYNC
import vault.medialibrary.library.WatchStatus
import vault.medialibrary.simkl.sync.SimklActivities
import java.time.OffsetDateTime
import java.util.UUID

data class WatchStatusSyncState(
    val activity: SimklActivities?,
    val lastCheckedAt: OffsetDateTime?,
    val revision: UUID? = null,
)

data class WatchStatusUpsert(
    val mediaId: UUID,
    val status: WatchStatus,
    val addedAt: OffsetDateTime?,
    val watchedAt: OffsetDateTime?,
)

data class WatchlistAccount(
    val id: UUID,
    val reconnectRequired: Boolean = false,
    val revision: UUID? = null,
    val initialized: Boolean = false,
    val lastCheckedAt: OffsetDateTime?,
)

@Repository
class WatchStatusRepository(private val dsl: DSLContext) {
    fun watchlistAccount(userId: UUID): WatchlistAccount? = dsl
        .select(
            LINKED_ACCOUNT.ID,
            WATCH_STATUS_SYNC.LAST_CHECKED_AT,
            LINKED_ACCOUNT.REAUTHORIZATION_REQUIRED,
            WATCH_STATUS_SYNC.REVISION,
            WATCH_STATUS_SYNC.LAST_RECONCILED_AT,
        ).from(LINKED_ACCOUNT)
        .leftJoin(WATCH_STATUS_SYNC)
        .on(WATCH_STATUS_SYNC.ACCOUNT_ID.eq(LINKED_ACCOUNT.ID))
        .where(LINKED_ACCOUNT.USER_ID.eq(userId))
        .and(LINKED_ACCOUNT.PROVIDER.eq(ServiceProvider.simkl))
        .fetchOne {
            WatchlistAccount(
                requireNotNull(it.value1()),
                it.value3() == true,
                it.value4(),
                it.value5() != null,
                it.value2(),
            )
        }

    /** Caller holds the transaction until the cursor and all statuses are published. */
    @Transactional(propagation = Propagation.MANDATORY)
    fun lockForPublication(accountId: UUID, generation: UUID, observed: WatchStatusSyncState?): Boolean =
        lockAccount(accountId, generation) && getSyncState(accountId) == observed

    @Transactional
    fun publishWrite(active: ActiveSimklConnection, item: WatchStatusUpsert): Boolean {
        val accountId = active.connectionId
        if (!lockAccount(accountId, active.authorizationGeneration)) {
            return false
        }
        if (item.status == WatchStatus.NONE) {
            dsl
                .deleteFrom(WATCH_STATUS)
                .where(WATCH_STATUS.ACCOUNT_ID.eq(accountId))
                .and(WATCH_STATUS.MEDIA_ID.eq(item.mediaId))
                .execute()
        } else {
            upsertWatchStatuses(accountId, listOf(item))
        }
        // Fence older in-flight refreshes without claiming the entire account was checked.
        dsl
            .insertInto(WATCH_STATUS_SYNC)
            .set(WATCH_STATUS_SYNC.ACCOUNT_ID, accountId)
            .onConflict(WATCH_STATUS_SYNC.ACCOUNT_ID)
            .doUpdate()
            .set(WATCH_STATUS_SYNC.REVISION, UUID.randomUUID())
            .execute()
        return true
    }

    private fun lockAccount(accountId: UUID, generation: UUID): Boolean {
        val current = dsl
            .select(LINKED_ACCOUNT.AUTHORIZATION_GENERATION)
            .from(LINKED_ACCOUNT)
            .where(LINKED_ACCOUNT.ID.eq(accountId))
            .and(LINKED_ACCOUNT.PROVIDER.eq(ServiceProvider.simkl))
            .and(LINKED_ACCOUNT.REAUTHORIZATION_REQUIRED.isFalse)
            .forUpdate()
            .fetchOne(LINKED_ACCOUNT.AUTHORIZATION_GENERATION)
        return current == generation
    }

    fun getSyncState(accountId: UUID): WatchStatusSyncState? {
        val row =
            dsl
                .selectFrom(WATCH_STATUS_SYNC)
                .where(WATCH_STATUS_SYNC.ACCOUNT_ID.eq(accountId))
                .fetchOne()
                ?: return null
        return WatchStatusSyncState(
            activity = row.lastReconciledAt?.let {
                SimklActivities(
                    row.remoteCursor,
                    row.moviesCursor,
                    row.plannedCursor,
                    row.completedCursor,
                    row.droppedCursor,
                    row.removedCursor,
                )
            },
            lastCheckedAt = row.lastCheckedAt,
            revision = row.revision,
        )
    }

    // The insert default provides a fresh UUID. A check without a publication keeps the saved revision.
    private fun revisionOnConflict(changed: Boolean) = if (changed) {
        DSL.excluded(WATCH_STATUS_SYNC.REVISION)
    } else {
        WATCH_STATUS_SYNC.REVISION
    }

    fun touchCheckedAt(accountId: UUID, checkedAt: OffsetDateTime, changed: Boolean = false) {
        dsl
            .insertInto(WATCH_STATUS_SYNC)
            .set(WATCH_STATUS_SYNC.ACCOUNT_ID, accountId)
            .set(WATCH_STATUS_SYNC.LAST_CHECKED_AT, checkedAt)
            .onConflict(WATCH_STATUS_SYNC.ACCOUNT_ID)
            .doUpdate()
            .set(WATCH_STATUS_SYNC.LAST_CHECKED_AT, checkedAt)
            .set(WATCH_STATUS_SYNC.REVISION, revisionOnConflict(changed))
            .execute()
    }

    fun saveSyncState(accountId: UUID, activity: SimklActivities, checkedAt: OffsetDateTime, changed: Boolean = true) {
        dsl
            .insertInto(WATCH_STATUS_SYNC)
            .set(WATCH_STATUS_SYNC.ACCOUNT_ID, accountId)
            .set(WATCH_STATUS_SYNC.REMOTE_CURSOR, activity.all)
            .set(WATCH_STATUS_SYNC.MOVIES_CURSOR, activity.moviesAll)
            .set(WATCH_STATUS_SYNC.PLANNED_CURSOR, activity.planned)
            .set(WATCH_STATUS_SYNC.COMPLETED_CURSOR, activity.completed)
            .set(WATCH_STATUS_SYNC.DROPPED_CURSOR, activity.dropped)
            .set(WATCH_STATUS_SYNC.REMOVED_CURSOR, activity.removed)
            .set(WATCH_STATUS_SYNC.LAST_CHECKED_AT, checkedAt)
            .set(WATCH_STATUS_SYNC.LAST_RECONCILED_AT, checkedAt)
            .onConflict(WATCH_STATUS_SYNC.ACCOUNT_ID)
            .doUpdate()
            .setNonKeyToExcluded()
            .set(WATCH_STATUS_SYNC.REVISION, revisionOnConflict(changed))
            .execute()
    }

    fun upsertWatchStatuses(accountId: UUID, items: List<WatchStatusUpsert>) {
        val status = WATCH_STATUS
        // Bound the number of bind parameters while keeping every chunk in the publication transaction.
        for (batch in items.chunked(1000)) {
            dsl
                .insertInto(
                    status,
                    status.ACCOUNT_ID,
                    status.MEDIA_ID,
                    status.STATUS,
                    status.ADDED_AT,
                    status.WATCHED_AT,
                ).valuesOfRows(
                    batch.map { DSL.row(accountId, it.mediaId, it.status.stored, it.addedAt, it.watchedAt) },
                ).onConflict(status.ACCOUNT_ID, status.MEDIA_ID)
                .doUpdate()
                .setNonKeyToExcluded()
                .where(
                    status.STATUS
                        .isDistinctFrom(DSL.excluded(status.STATUS))
                        .or(status.ADDED_AT.isDistinctFrom(DSL.excluded(status.ADDED_AT)))
                        .or(status.WATCHED_AT.isDistinctFrom(DSL.excluded(status.WATCHED_AT))),
                ).execute()
        }
    }

    fun retainOnlySimklIds(accountId: UUID, activeSimklIds: Set<Long>): Int {
        val account = WATCH_STATUS.ACCOUNT_ID.eq(accountId)
        if (activeSimklIds.isEmpty()) {
            return dsl.deleteFrom(WATCH_STATUS).where(account).execute()
        }
        val activeStrings = activeSimklIds.map(Long::toString)
        val activeMediaIds =
            dsl
                .select(MEDIA_EXTERNAL_ID.MEDIA_ID)
                .from(MEDIA_EXTERNAL_ID)
                .where(
                    MEDIA_EXTERNAL_ID.SOURCE
                        .eq(MovieIdNamespace.SIMKL.code)
                        .and(MEDIA_EXTERNAL_ID.EXTERNAL_ID.eq(DSL.any(DSL.value(activeStrings.toTypedArray())))),
                )
        return dsl
            .deleteFrom(WATCH_STATUS)
            .where(account.and(WATCH_STATUS.MEDIA_ID.notIn(activeMediaIds)))
            .execute()
    }
}
