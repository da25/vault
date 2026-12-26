package vault.medialibrary.watchlist.simkl

import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.stereotype.Repository
import vault.medialibrary.jooq.tables.references.SIMKL_ACCOUNT_SYNC
import vault.medialibrary.jooq.tables.references.SIMKL_MOVIE_CACHE
import vault.medialibrary.jooq.tables.references.SIMKL_WATCHLIST_ITEM
import vault.medialibrary.simkl.SimklMovieDetail
import vault.medialibrary.simkl.SimklWatchlistItem
import vault.medialibrary.watchlist.WatchlistSort
import java.time.OffsetDateTime
import java.time.ZoneOffset

data class SimklAccountSyncState(
    val lastActivitiesAll: String?,
    val lastMoviesPlanToWatch: String?,
    val lastCheckedAt: OffsetDateTime?,
    val lastReconciledAt: OffsetDateTime? = null,
)

data class WatchlistJoinedRow(
    val item: SimklWatchlistItem,
    val detail: SimklMovieDetail?,
)

data class WatchlistQueryPage(
    val rows: List<WatchlistJoinedRow>,
    val hasMore: Boolean,
)

@Repository
class SimklWatchlistRepository(private val dsl: DSLContext) {
    fun getSyncState(simklAccountId: String): SimklAccountSyncState? {
        val row =
            dsl
                .selectFrom(SIMKL_ACCOUNT_SYNC)
                .where(SIMKL_ACCOUNT_SYNC.SIMKL_ACCOUNT_ID.eq(simklAccountId))
                .fetchOne()
                ?: return null
        return SimklAccountSyncState(
            lastActivitiesAll = row.lastActivitiesAll,
            lastMoviesPlanToWatch = row.lastMoviesPlantowatch,
            lastCheckedAt = row.lastCheckedAt,
            lastReconciledAt = row.lastReconciledAt,
        )
    }

    fun touchCheckedAt(simklAccountId: String, checkedAt: OffsetDateTime) {
        dsl
            .insertInto(SIMKL_ACCOUNT_SYNC)
            .set(SIMKL_ACCOUNT_SYNC.SIMKL_ACCOUNT_ID, simklAccountId)
            .set(SIMKL_ACCOUNT_SYNC.LAST_CHECKED_AT, checkedAt)
            .onConflict(SIMKL_ACCOUNT_SYNC.SIMKL_ACCOUNT_ID)
            .doUpdate()
            .set(SIMKL_ACCOUNT_SYNC.LAST_CHECKED_AT, checkedAt)
            .execute()
    }

    fun saveSyncState(
        simklAccountId: String,
        activitiesAll: String?,
        moviesPlanToWatch: String?,
        checkedAt: OffsetDateTime,
        reconciledAt: OffsetDateTime,
    ) {
        dsl
            .insertInto(SIMKL_ACCOUNT_SYNC)
            .set(SIMKL_ACCOUNT_SYNC.SIMKL_ACCOUNT_ID, simklAccountId)
            .set(SIMKL_ACCOUNT_SYNC.LAST_ACTIVITIES_ALL, activitiesAll)
            .set(SIMKL_ACCOUNT_SYNC.LAST_MOVIES_PLANTOWATCH, moviesPlanToWatch)
            .set(SIMKL_ACCOUNT_SYNC.LAST_CHECKED_AT, checkedAt)
            .set(SIMKL_ACCOUNT_SYNC.LAST_RECONCILED_AT, reconciledAt)
            .onConflict(SIMKL_ACCOUNT_SYNC.SIMKL_ACCOUNT_ID)
            .doUpdate()
            .set(SIMKL_ACCOUNT_SYNC.LAST_ACTIVITIES_ALL, activitiesAll)
            .set(SIMKL_ACCOUNT_SYNC.LAST_MOVIES_PLANTOWATCH, moviesPlanToWatch)
            .set(SIMKL_ACCOUNT_SYNC.LAST_CHECKED_AT, checkedAt)
            .set(SIMKL_ACCOUNT_SYNC.LAST_RECONCILED_AT, reconciledAt)
            .execute()
    }

    fun upsertWatchlistItems(simklAccountId: String, items: List<SimklWatchlistItem>) {
        if (items.isEmpty()) {
            return
        }
        val queries =
            items.map { item ->
                dsl
                    .insertInto(SIMKL_WATCHLIST_ITEM)
                    .set(SIMKL_WATCHLIST_ITEM.SIMKL_ACCOUNT_ID, simklAccountId)
                    .set(SIMKL_WATCHLIST_ITEM.SIMKL_ID, item.simklId)
                    .set(SIMKL_WATCHLIST_ITEM.SLUG, item.slug)
                    .set(SIMKL_WATCHLIST_ITEM.IMDB_ID, item.imdbId)
                    .set(SIMKL_WATCHLIST_ITEM.TMDB_ID, item.tmdbId)
                    .set(SIMKL_WATCHLIST_ITEM.TITLE, item.title)
                    .set(SIMKL_WATCHLIST_ITEM.YEAR, item.year)
                    .set(SIMKL_WATCHLIST_ITEM.POSTER_PATH, item.posterPath)
                    .set(SIMKL_WATCHLIST_ITEM.ADDED_AT, item.addedAt)
                    .onConflict(SIMKL_WATCHLIST_ITEM.SIMKL_ACCOUNT_ID, SIMKL_WATCHLIST_ITEM.SIMKL_ID)
                    .doUpdate()
                    .set(SIMKL_WATCHLIST_ITEM.SLUG, item.slug)
                    .set(SIMKL_WATCHLIST_ITEM.IMDB_ID, item.imdbId)
                    .set(SIMKL_WATCHLIST_ITEM.TMDB_ID, item.tmdbId)
                    .set(SIMKL_WATCHLIST_ITEM.TITLE, item.title)
                    .set(SIMKL_WATCHLIST_ITEM.YEAR, item.year)
                    .set(SIMKL_WATCHLIST_ITEM.POSTER_PATH, item.posterPath)
                    .set(SIMKL_WATCHLIST_ITEM.ADDED_AT, item.addedAt)
            }
        dsl.batch(queries).execute()
    }

    fun retainOnlySimklIds(simklAccountId: String, activeIds: Set<Long>): Int = if (activeIds.isEmpty()) {
        dsl
            .deleteFrom(SIMKL_WATCHLIST_ITEM)
            .where(SIMKL_WATCHLIST_ITEM.SIMKL_ACCOUNT_ID.eq(simklAccountId))
            .execute()
    } else {
        dsl
            .deleteFrom(SIMKL_WATCHLIST_ITEM)
            .where(SIMKL_WATCHLIST_ITEM.SIMKL_ACCOUNT_ID.eq(simklAccountId))
            .and(
                DSL.condition(
                    "{0} <> ALL({1})",
                    SIMKL_WATCHLIST_ITEM.SIMKL_ID,
                    DSL.value(activeIds.toTypedArray()),
                ),
            ).execute()
    }

    fun queryPage(
        simklAccountId: String,
        sort: WatchlistSort,
        search: String,
        offset: Int,
        limit: Int,
    ): WatchlistQueryPage {
        val trimmed = search.trim()
        val condition =
            if (trimmed.isEmpty()) {
                SIMKL_WATCHLIST_ITEM.SIMKL_ACCOUNT_ID.eq(simklAccountId)
            } else {
                SIMKL_WATCHLIST_ITEM.SIMKL_ACCOUNT_ID
                    .eq(simklAccountId)
                    .and(SIMKL_WATCHLIST_ITEM.TITLE.containsIgnoreCase(trimmed))
            }
        val orderBy =
            when (sort) {
                WatchlistSort.RELEASED -> listOf(
                    SIMKL_WATCHLIST_ITEM.YEAR.desc().nullsLast(),
                    SIMKL_WATCHLIST_ITEM.ADDED_AT.desc().nullsLast(),
                    SIMKL_WATCHLIST_ITEM.SIMKL_ID.asc(),
                )

                WatchlistSort.RECENT -> listOf(
                    SIMKL_WATCHLIST_ITEM.ADDED_AT.desc().nullsLast(),
                    SIMKL_WATCHLIST_ITEM.SIMKL_ID.asc(),
                )

                WatchlistSort.TITLE -> listOf(
                    DSL.lower(SIMKL_WATCHLIST_ITEM.TITLE).asc(),
                    SIMKL_WATCHLIST_ITEM.SIMKL_ID.asc(),
                )
            }

        val fetched =
            dsl
                .select(
                    SIMKL_WATCHLIST_ITEM.SIMKL_ID,
                    SIMKL_WATCHLIST_ITEM.SLUG,
                    SIMKL_WATCHLIST_ITEM.IMDB_ID,
                    SIMKL_WATCHLIST_ITEM.TMDB_ID,
                    SIMKL_WATCHLIST_ITEM.TITLE,
                    SIMKL_WATCHLIST_ITEM.YEAR,
                    SIMKL_WATCHLIST_ITEM.POSTER_PATH,
                    SIMKL_WATCHLIST_ITEM.ADDED_AT,
                    SIMKL_MOVIE_CACHE.SIMKL_ID,
                    SIMKL_MOVIE_CACHE.SLUG,
                    SIMKL_MOVIE_CACHE.IMDB_ID,
                    SIMKL_MOVIE_CACHE.TMDB_ID,
                    SIMKL_MOVIE_CACHE.FANART_PATH,
                    SIMKL_MOVIE_CACHE.LOGO_PATH,
                    SIMKL_MOVIE_CACHE.POSTER_PATH,
                    SIMKL_MOVIE_CACHE.YOUTUBE_TRAILER_KEY,
                    SIMKL_MOVIE_CACHE.RATING,
                    SIMKL_MOVIE_CACHE.RUNTIME_MINUTES,
                    SIMKL_MOVIE_CACHE.GENRES,
                    SIMKL_MOVIE_CACHE.DIRECTOR,
                ).from(SIMKL_WATCHLIST_ITEM)
                .leftJoin(SIMKL_MOVIE_CACHE)
                .on(SIMKL_MOVIE_CACHE.SIMKL_ID.eq(SIMKL_WATCHLIST_ITEM.SIMKL_ID))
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
            slice.map { record ->
                val simklId = requireNotNull(record[SIMKL_WATCHLIST_ITEM.SIMKL_ID])
                val item =
                    SimklWatchlistItem(
                        simklId = simklId,
                        slug = record[SIMKL_WATCHLIST_ITEM.SLUG],
                        imdbId = record[SIMKL_WATCHLIST_ITEM.IMDB_ID],
                        title = requireNotNull(record[SIMKL_WATCHLIST_ITEM.TITLE]),
                        year = record[SIMKL_WATCHLIST_ITEM.YEAR],
                        posterPath = record[SIMKL_WATCHLIST_ITEM.POSTER_PATH],
                        addedAt = record[SIMKL_WATCHLIST_ITEM.ADDED_AT],
                        tmdbId = record[SIMKL_WATCHLIST_ITEM.TMDB_ID],
                    )
                val cachedId = record[SIMKL_MOVIE_CACHE.SIMKL_ID]
                val detail =
                    if (cachedId != null) {
                        SimklMovieDetail(
                            simklId = cachedId,
                            slug = record[SIMKL_MOVIE_CACHE.SLUG],
                            imdbId = record[SIMKL_MOVIE_CACHE.IMDB_ID],
                            fanartPath = record[SIMKL_MOVIE_CACHE.FANART_PATH],
                            logoPath = record[SIMKL_MOVIE_CACHE.LOGO_PATH],
                            posterPath = record[SIMKL_MOVIE_CACHE.POSTER_PATH],
                            youtubeTrailerKey = record[SIMKL_MOVIE_CACHE.YOUTUBE_TRAILER_KEY],
                            rating = record[SIMKL_MOVIE_CACHE.RATING],
                            runtimeMinutes = record[SIMKL_MOVIE_CACHE.RUNTIME_MINUTES],
                            genres = record[SIMKL_MOVIE_CACHE.GENRES]?.filterNotNull() ?: emptyList(),
                            director = record[SIMKL_MOVIE_CACHE.DIRECTOR],
                            tmdbId = record[SIMKL_MOVIE_CACHE.TMDB_ID],
                        )
                    } else {
                        null
                    }
                WatchlistJoinedRow(item = item, detail = detail)
            }
        return WatchlistQueryPage(rows = rows, hasMore = hasMore)
    }

    fun upsertMovieDetails(details: List<SimklMovieDetail>) {
        if (details.isEmpty()) {
            return
        }
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        val queries =
            details.map { detail ->
                val genresArray: Array<String?> = detail.genres.toTypedArray()
                dsl
                    .insertInto(SIMKL_MOVIE_CACHE)
                    .set(SIMKL_MOVIE_CACHE.SIMKL_ID, detail.simklId)
                    .set(SIMKL_MOVIE_CACHE.SLUG, detail.slug)
                    .set(SIMKL_MOVIE_CACHE.IMDB_ID, detail.imdbId)
                    .set(SIMKL_MOVIE_CACHE.TMDB_ID, detail.tmdbId)
                    .set(SIMKL_MOVIE_CACHE.FANART_PATH, detail.fanartPath)
                    .set(SIMKL_MOVIE_CACHE.LOGO_PATH, detail.logoPath)
                    .set(SIMKL_MOVIE_CACHE.POSTER_PATH, detail.posterPath)
                    .set(SIMKL_MOVIE_CACHE.YOUTUBE_TRAILER_KEY, detail.youtubeTrailerKey)
                    .set(SIMKL_MOVIE_CACHE.RATING, detail.rating)
                    .set(SIMKL_MOVIE_CACHE.RUNTIME_MINUTES, detail.runtimeMinutes)
                    .set(SIMKL_MOVIE_CACHE.GENRES, genresArray)
                    .set(SIMKL_MOVIE_CACHE.DIRECTOR, detail.director)
                    .set(SIMKL_MOVIE_CACHE.CACHED_AT, now)
                    .onConflict(SIMKL_MOVIE_CACHE.SIMKL_ID)
                    .doUpdate()
                    .set(SIMKL_MOVIE_CACHE.SLUG, detail.slug)
                    .set(SIMKL_MOVIE_CACHE.IMDB_ID, detail.imdbId)
                    .set(SIMKL_MOVIE_CACHE.TMDB_ID, detail.tmdbId)
                    .set(SIMKL_MOVIE_CACHE.FANART_PATH, detail.fanartPath)
                    .set(SIMKL_MOVIE_CACHE.LOGO_PATH, detail.logoPath)
                    .set(SIMKL_MOVIE_CACHE.POSTER_PATH, detail.posterPath)
                    .set(SIMKL_MOVIE_CACHE.YOUTUBE_TRAILER_KEY, detail.youtubeTrailerKey)
                    .set(SIMKL_MOVIE_CACHE.RATING, detail.rating)
                    .set(SIMKL_MOVIE_CACHE.RUNTIME_MINUTES, detail.runtimeMinutes)
                    .set(SIMKL_MOVIE_CACHE.GENRES, genresArray)
                    .set(SIMKL_MOVIE_CACHE.DIRECTOR, detail.director)
                    .set(SIMKL_MOVIE_CACHE.CACHED_AT, now)
            }
        dsl.batch(queries).execute()
    }
}
