package vault.medialibrary.watchlist.simkl

import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.stereotype.Repository
import vault.medialibrary.MediaMetadataSources
import vault.medialibrary.jooq.tables.references.MEDIA
import vault.medialibrary.jooq.tables.references.MEDIA_EXTERNAL_ID
import vault.medialibrary.jooq.tables.references.MEDIA_METADATA_SYNC
import vault.medialibrary.jooq.tables.references.WATCH_STATUS
import vault.medialibrary.jooq.tables.references.WATCH_STATUS_SYNC
import vault.medialibrary.simkl.SimklMovieIds
import vault.medialibrary.watchlist.WatchlistSort
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.UUID

const val STATUS_PLAN_TO_WATCH = "plan_to_watch"
const val STATUS_WATCHED = "watched"
const val STATUS_DROPPED = "dropped"

data class WatchStatusSyncState(
    val remoteCursor: String?,
    val moviesCursor: String?,
    val lastCheckedAt: OffsetDateTime?,
    val lastReconciledAt: OffsetDateTime? = null,
)

data class WatchStatusUpsert(
    val mediaId: UUID,
    val status: String,
    val addedAt: OffsetDateTime?,
    val watchedAt: OffsetDateTime?,
)

data class WatchlistCanonicalRow(
    val mediaId: UUID,
    val simklId: Long,
    val simklSlug: String?,
    val imdbId: String?,
    val tmdbId: Long?,
    val title: String,
    val year: Int?,
    val releasedDate: LocalDate?,
    val backdropUrl: String?,
    val posterUrl: String?,
    val logoUrl: String?,
    val youtubeTrailerKey: String?,
    val runtimeMinutes: Int?,
    val genres: List<String>,
    val simklHydrated: Boolean,
)

data class WatchlistQueryPage(
    val rows: List<WatchlistCanonicalRow>,
    val hasMore: Boolean,
)

@Repository
class SimklWatchlistRepository(private val dsl: DSLContext) {
    fun getSyncState(accountId: UUID): WatchStatusSyncState? {
        val row =
            dsl
                .selectFrom(WATCH_STATUS_SYNC)
                .where(WATCH_STATUS_SYNC.ACCOUNT_ID.eq(accountId))
                .fetchOne()
                ?: return null
        return WatchStatusSyncState(
            remoteCursor = row.remoteCursor,
            moviesCursor = row.moviesCursor,
            lastCheckedAt = row.lastCheckedAt,
            lastReconciledAt = row.lastReconciledAt,
        )
    }

    fun touchCheckedAt(accountId: UUID, checkedAt: OffsetDateTime) {
        dsl
            .insertInto(WATCH_STATUS_SYNC)
            .set(WATCH_STATUS_SYNC.ACCOUNT_ID, accountId)
            .set(WATCH_STATUS_SYNC.LAST_CHECKED_AT, checkedAt)
            .onConflict(WATCH_STATUS_SYNC.ACCOUNT_ID)
            .doUpdate()
            .set(WATCH_STATUS_SYNC.LAST_CHECKED_AT, checkedAt)
            .execute()
    }

    fun saveSyncState(
        accountId: UUID,
        remoteCursor: String?,
        moviesCursor: String?,
        checkedAt: OffsetDateTime,
        reconciledAt: OffsetDateTime,
    ) {
        dsl
            .insertInto(WATCH_STATUS_SYNC)
            .set(WATCH_STATUS_SYNC.ACCOUNT_ID, accountId)
            .set(WATCH_STATUS_SYNC.REMOTE_CURSOR, remoteCursor)
            .set(WATCH_STATUS_SYNC.MOVIES_CURSOR, moviesCursor)
            .set(WATCH_STATUS_SYNC.LAST_CHECKED_AT, checkedAt)
            .set(WATCH_STATUS_SYNC.LAST_RECONCILED_AT, reconciledAt)
            .onConflict(WATCH_STATUS_SYNC.ACCOUNT_ID)
            .doUpdate()
            .set(WATCH_STATUS_SYNC.REMOTE_CURSOR, remoteCursor)
            .set(WATCH_STATUS_SYNC.MOVIES_CURSOR, moviesCursor)
            .set(WATCH_STATUS_SYNC.LAST_CHECKED_AT, checkedAt)
            .set(WATCH_STATUS_SYNC.LAST_RECONCILED_AT, reconciledAt)
            .execute()
    }

    fun upsertWatchStatuses(accountId: UUID, items: List<WatchStatusUpsert>) {
        if (items.isEmpty()) {
            return
        }
        val queries =
            items.map { item ->
                dsl
                    .insertInto(WATCH_STATUS)
                    .set(WATCH_STATUS.ACCOUNT_ID, accountId)
                    .set(WATCH_STATUS.MEDIA_ID, item.mediaId)
                    .set(WATCH_STATUS.STATUS, item.status)
                    .set(WATCH_STATUS.ADDED_AT, item.addedAt)
                    .set(WATCH_STATUS.WATCHED_AT, item.watchedAt)
                    .onConflict(WATCH_STATUS.ACCOUNT_ID, WATCH_STATUS.MEDIA_ID)
                    .doUpdate()
                    .set(WATCH_STATUS.STATUS, item.status)
                    .set(WATCH_STATUS.ADDED_AT, item.addedAt)
                    .set(WATCH_STATUS.WATCHED_AT, item.watchedAt)
            }
        dsl.batch(queries).execute()
    }

    fun retainOnlySimklIds(accountId: UUID, activeSimklIds: Set<Long>, statusFilter: String? = null): Int {
        val base = WATCH_STATUS.ACCOUNT_ID.eq(accountId)
        val withStatus =
            if (statusFilter != null) {
                base.and(WATCH_STATUS.STATUS.eq(statusFilter))
            } else {
                base
            }
        if (activeSimklIds.isEmpty()) {
            return dsl.deleteFrom(WATCH_STATUS).where(withStatus).execute()
        }
        val activeStrings = activeSimklIds.map(Long::toString)
        val activeMediaIds =
            dsl
                .select(MEDIA_EXTERNAL_ID.MEDIA_ID)
                .from(MEDIA_EXTERNAL_ID)
                .where(
                    MEDIA_EXTERNAL_ID.SOURCE
                        .eq(MediaMetadataSources.SIMKL)
                        .and(MEDIA_EXTERNAL_ID.EXTERNAL_ID.`in`(activeStrings)),
                )
        return dsl
            .deleteFrom(WATCH_STATUS)
            .where(withStatus.and(WATCH_STATUS.MEDIA_ID.notIn(activeMediaIds)))
            .execute()
    }

    fun queryPlanToWatchPage(
        accountId: UUID,
        sort: WatchlistSort,
        search: String,
        offset: Int,
        limit: Int,
    ): WatchlistQueryPage {
        val simklExt = MEDIA_EXTERNAL_ID.`as`("simkl_ext")
        val imdbExt = MEDIA_EXTERNAL_ID.`as`("imdb_ext")
        val tmdbExt = MEDIA_EXTERNAL_ID.`as`("tmdb_ext")
        val simklSync = MEDIA_METADATA_SYNC.`as`("simkl_sync")

        val trimmed = search.trim()
        val baseCondition =
            WATCH_STATUS.ACCOUNT_ID
                .eq(accountId)
                .and(WATCH_STATUS.STATUS.eq(STATUS_PLAN_TO_WATCH))
        val condition =
            if (trimmed.isEmpty()) {
                baseCondition
            } else {
                baseCondition.and(MEDIA.TITLE.containsIgnoreCase(trimmed))
            }

        val effectiveReleaseDate =
            DSL.coalesce(
                MEDIA.RELEASED_DATE,
                DSL.field(
                    "CASE WHEN {0} > 0 THEN make_date({0}, 1, 1) END",
                    LocalDate::class.java,
                    MEDIA.YEAR,
                ),
            )
        val orderBy =
            when (sort) {
                WatchlistSort.RELEASED -> listOf(
                    effectiveReleaseDate.desc().nullsLast(),
                    WATCH_STATUS.ADDED_AT.desc().nullsLast(),
                    MEDIA.ID.asc(),
                )

                WatchlistSort.RECENT -> listOf(
                    WATCH_STATUS.ADDED_AT.desc().nullsLast(),
                    MEDIA.ID.asc(),
                )

                WatchlistSort.TITLE -> listOf(
                    DSL.lower(MEDIA.TITLE).asc(),
                    MEDIA.ID.asc(),
                )
            }

        val fetched =
            dsl
                .select(
                    MEDIA.ID,
                    simklExt.EXTERNAL_ID,
                    simklExt.SLUG,
                    imdbExt.EXTERNAL_ID,
                    tmdbExt.EXTERNAL_ID,
                    MEDIA.TITLE,
                    MEDIA.YEAR,
                    MEDIA.RELEASED_DATE,
                    MEDIA.BACKDROP_URL,
                    MEDIA.POSTER_URL,
                    MEDIA.LOGO_URL,
                    MEDIA.YOUTUBE_TRAILER_KEY,
                    MEDIA.RUNTIME_MINUTES,
                    MEDIA.GENRES,
                    simklSync.SCHEMA_VERSION,
                ).from(WATCH_STATUS)
                .join(MEDIA)
                .on(MEDIA.ID.eq(WATCH_STATUS.MEDIA_ID))
                .join(simklExt)
                .on(simklExt.MEDIA_ID.eq(MEDIA.ID).and(simklExt.SOURCE.eq(MediaMetadataSources.SIMKL)))
                .leftJoin(imdbExt)
                .on(imdbExt.MEDIA_ID.eq(MEDIA.ID).and(imdbExt.SOURCE.eq(MediaMetadataSources.IMDB)))
                .leftJoin(tmdbExt)
                .on(tmdbExt.MEDIA_ID.eq(MEDIA.ID).and(tmdbExt.SOURCE.eq(MediaMetadataSources.TMDB)))
                .leftJoin(simklSync)
                .on(simklSync.MEDIA_ID.eq(MEDIA.ID).and(simklSync.SOURCE.eq(MediaMetadataSources.SIMKL)))
                .where(condition)
                .orderBy(orderBy)
                .limit(limit + 1)
                .offset(offset)
                .fetch()

        val hasMore = fetched.size > limit
        val slice =
            if (hasMore) {
                fetched.subList(0, limit)
            } else {
                fetched
            }
        val rows =
            slice.mapNotNull { record ->
                val simklId = record[simklExt.EXTERNAL_ID]?.toLongOrNull() ?: return@mapNotNull null
                WatchlistCanonicalRow(
                    mediaId = requireNotNull(record[MEDIA.ID]),
                    simklId = simklId,
                    simklSlug = record[simklExt.SLUG],
                    imdbId = record[imdbExt.EXTERNAL_ID],
                    tmdbId = record[tmdbExt.EXTERNAL_ID]?.toLongOrNull(),
                    title = requireNotNull(record[MEDIA.TITLE]),
                    year = record[MEDIA.YEAR],
                    releasedDate = record[MEDIA.RELEASED_DATE],
                    backdropUrl = record[MEDIA.BACKDROP_URL],
                    posterUrl = record[MEDIA.POSTER_URL],
                    logoUrl = record[MEDIA.LOGO_URL],
                    youtubeTrailerKey = record[MEDIA.YOUTUBE_TRAILER_KEY],
                    runtimeMinutes = record[MEDIA.RUNTIME_MINUTES],
                    genres = record[MEDIA.GENRES]?.filterNotNull() ?: emptyList(),
                    simklHydrated = (record[simklSync.SCHEMA_VERSION] ?: 0) >= SIMKL_METADATA_SCHEMA_VERSION,
                )
            }
        return WatchlistQueryPage(rows = rows, hasMore = hasMore)
    }

    fun findExternalIds(mediaId: UUID): SimklMovieIds? {
        val exists =
            dsl.fetchExists(
                dsl
                    .selectOne()
                    .from(MEDIA)
                    .where(MEDIA.ID.eq(mediaId)),
            )
        if (!exists) {
            return null
        }
        val rows =
            dsl
                .select(MEDIA_EXTERNAL_ID.SOURCE, MEDIA_EXTERNAL_ID.EXTERNAL_ID)
                .from(MEDIA_EXTERNAL_ID)
                .where(MEDIA_EXTERNAL_ID.MEDIA_ID.eq(mediaId))
                .fetch()
        var simklId: Long? = null
        var imdbId: String? = null
        var tmdbId: Long? = null
        for (row in rows) {
            val source = row[MEDIA_EXTERNAL_ID.SOURCE]?.lowercase()
            val value = row[MEDIA_EXTERNAL_ID.EXTERNAL_ID]?.trim()
            when (source) {
                MediaMetadataSources.SIMKL -> simklId = value?.toLongOrNull()
                MediaMetadataSources.IMDB -> imdbId = value?.takeIf { it.isNotEmpty() }
                MediaMetadataSources.TMDB -> tmdbId = value?.toLongOrNull()
            }
        }
        return SimklMovieIds(simklId = simklId, imdbId = imdbId, tmdbId = tmdbId)
    }

    fun upsertSingleWatchStatus(
        accountId: UUID,
        mediaId: UUID,
        status: String,
        addedAt: OffsetDateTime?,
        watchedAt: OffsetDateTime?,
    ) {
        dsl
            .insertInto(WATCH_STATUS)
            .set(WATCH_STATUS.ACCOUNT_ID, accountId)
            .set(WATCH_STATUS.MEDIA_ID, mediaId)
            .set(WATCH_STATUS.STATUS, status)
            .set(WATCH_STATUS.ADDED_AT, addedAt)
            .set(WATCH_STATUS.WATCHED_AT, watchedAt)
            .onConflict(WATCH_STATUS.ACCOUNT_ID, WATCH_STATUS.MEDIA_ID)
            .doUpdate()
            .set(WATCH_STATUS.STATUS, status)
            .set(WATCH_STATUS.ADDED_AT, addedAt)
            .set(WATCH_STATUS.WATCHED_AT, watchedAt)
            .execute()
    }

    fun deleteSingleWatchStatus(accountId: UUID, mediaId: UUID) {
        dsl
            .deleteFrom(WATCH_STATUS)
            .where(
                WATCH_STATUS.ACCOUNT_ID
                    .eq(accountId)
                    .and(WATCH_STATUS.MEDIA_ID.eq(mediaId)),
            ).execute()
    }
}
