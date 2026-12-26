package vault.medialibrary.media

import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Repository
import vault.medialibrary.CursorPage
import vault.medialibrary.DomainException
import vault.medialibrary.MediaMetadataSources
import vault.medialibrary.UserLibraryLookup
import vault.medialibrary.UserLibraryMatches
import vault.medialibrary.jooq.tables.references.ENTRY_IDENTIFICATION
import vault.medialibrary.jooq.tables.references.INVENTORY_ENTRY
import vault.medialibrary.jooq.tables.references.INVENTORY_SYNC
import vault.medialibrary.jooq.tables.references.LINKED_ACCOUNT
import vault.medialibrary.jooq.tables.references.MEDIA
import vault.medialibrary.jooq.tables.references.MEDIA_EXTERNAL_ID
import vault.medialibrary.jooq.tables.references.WATCH_STATUS
import java.net.URI
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.UUID

private const val WATCHED_STATUS = "watched"

enum class MediaSort { RECENT, TITLE }

enum class MediaWatchedFilter { ALL, UNWATCHED, WATCHED }

@Suppress("EnumEntryName")
enum class MediaType { movie, }

class MediaNotFound : DomainException(HttpStatus.NOT_FOUND, "Media not found")

class MediaConnectionNotFound : DomainException(HttpStatus.NOT_FOUND, "Connection not found")

data class Media(
    val id: UUID,
    val type: MediaType,
    val title: String,
    val backdropUrl: URI?,
    val youtubeTrailerKey: String?,
    val connectionIds: Set<UUID>,
    val watched: Boolean = false,
    val watchedAt: OffsetDateTime? = null,
    val releasedDate: LocalDate? = null,
    val runtimeMinutes: Int? = null,
    val genres: List<String> = emptyList(),
)

data class MediaEntry(
    val id: UUID,
    val connectionId: UUID,
    val name: String,
    val sizeBytes: Long,
    val videoResolution: String?,
)

@Repository
class MediaRepository(private val dsl: DSLContext) : UserLibraryLookup {
    override fun findOwnedMediaIds(userId: UUID, mediaIds: Set<UUID>): Set<UUID> {
        if (mediaIds.isEmpty()) {
            return emptySet()
        }
        return dsl
            .selectDistinct(ENTRY_IDENTIFICATION.MEDIA_ID)
            .from(ENTRY_IDENTIFICATION)
            .join(INVENTORY_ENTRY)
            .on(INVENTORY_ENTRY.ID.eq(ENTRY_IDENTIFICATION.ENTRY_ID))
            .join(INVENTORY_SYNC)
            .on(INVENTORY_SYNC.ACCOUNT_ID.eq(INVENTORY_ENTRY.ACCOUNT_ID))
            .join(LINKED_ACCOUNT)
            .on(LINKED_ACCOUNT.ID.eq(INVENTORY_ENTRY.ACCOUNT_ID))
            .where(
                LINKED_ACCOUNT.USER_ID
                    .eq(userId)
                    .and(INVENTORY_ENTRY.LAST_SEEN_EPOCH.ge(INVENTORY_SYNC.COMPLETED_EPOCH))
                    .and(ENTRY_IDENTIFICATION.MEDIA_ID.`in`(mediaIds)),
            ).fetchSet(ENTRY_IDENTIFICATION.MEDIA_ID)
            .filterNotNull()
            .toSet()
    }

    override fun findMovies(userId: UUID, tmdbIds: Set<Long>, imdbIds: Set<String>): UserLibraryMatches {
        if (tmdbIds.isEmpty() && imdbIds.isEmpty()) {
            return UserLibraryMatches()
        }
        val tmdbStrs = tmdbIds.map(Long::toString)
        val idMatch =
            when {
                tmdbStrs.isNotEmpty() && imdbIds.isNotEmpty() ->
                    MEDIA_EXTERNAL_ID.SOURCE
                        .eq(MediaMetadataSources.TMDB)
                        .and(MEDIA_EXTERNAL_ID.EXTERNAL_ID.`in`(tmdbStrs))
                        .or(
                            MEDIA_EXTERNAL_ID.SOURCE
                                .eq(MediaMetadataSources.IMDB)
                                .and(MEDIA_EXTERNAL_ID.EXTERNAL_ID.`in`(imdbIds)),
                        )

                tmdbStrs.isNotEmpty() ->
                    MEDIA_EXTERNAL_ID.SOURCE
                        .eq(MediaMetadataSources.TMDB)
                        .and(MEDIA_EXTERNAL_ID.EXTERNAL_ID.`in`(tmdbStrs))

                else ->
                    MEDIA_EXTERNAL_ID.SOURCE
                        .eq(MediaMetadataSources.IMDB)
                        .and(MEDIA_EXTERNAL_ID.EXTERNAL_ID.`in`(imdbIds))
            }
        val rows =
            dsl
                .selectDistinct(
                    MEDIA_EXTERNAL_ID.MEDIA_ID,
                    MEDIA_EXTERNAL_ID.SOURCE,
                    MEDIA_EXTERNAL_ID.EXTERNAL_ID,
                ).from(MEDIA_EXTERNAL_ID)
                .join(MEDIA)
                .on(MEDIA.ID.eq(MEDIA_EXTERNAL_ID.MEDIA_ID))
                .join(ENTRY_IDENTIFICATION)
                .on(ENTRY_IDENTIFICATION.MEDIA_ID.eq(MEDIA.ID))
                .join(INVENTORY_ENTRY)
                .on(INVENTORY_ENTRY.ID.eq(ENTRY_IDENTIFICATION.ENTRY_ID))
                .join(INVENTORY_SYNC)
                .on(INVENTORY_SYNC.ACCOUNT_ID.eq(INVENTORY_ENTRY.ACCOUNT_ID))
                .join(LINKED_ACCOUNT)
                .on(LINKED_ACCOUNT.ID.eq(INVENTORY_ENTRY.ACCOUNT_ID))
                .where(
                    LINKED_ACCOUNT.USER_ID
                        .eq(userId)
                        .and(INVENTORY_ENTRY.LAST_SEEN_EPOCH.ge(INVENTORY_SYNC.COMPLETED_EPOCH))
                        .and(MEDIA.TYPE.eq(MediaType.movie.name))
                        .and(idMatch),
                ).fetch()
        val byTmdbId = mutableMapOf<Long, UUID>()
        val byImdbId = mutableMapOf<String, UUID>()
        for (row in rows) {
            val mediaId = requireNotNull(row[MEDIA_EXTERNAL_ID.MEDIA_ID])
            val source = row[MEDIA_EXTERNAL_ID.SOURCE]
            val extId = row[MEDIA_EXTERNAL_ID.EXTERNAL_ID] ?: continue
            when (source) {
                MediaMetadataSources.TMDB -> extId.toLongOrNull()?.let { byTmdbId[it] = mediaId }
                MediaMetadataSources.IMDB -> byImdbId[extId] = mediaId
            }
        }
        return UserLibraryMatches(byTmdbId = byTmdbId, byImdbId = byImdbId)
    }

    fun list(
        userId: UUID,
        type: MediaType,
        sort: MediaSort,
        search: String,
        cursor: String?,
        limit: Int,
        connectionIds: Set<UUID> = emptySet(),
        watched: MediaWatchedFilter = MediaWatchedFilter.ALL,
    ): CursorPage<Media> {
        val connectionFilter = connectionCondition(userId, connectionIds)
        val recentMediaId = ENTRY_IDENTIFICATION.MEDIA_ID.`as`("media_id")
        val recentAddedAt = DSL.max(INVENTORY_ENTRY.ADDED_AT).`as`("recent_added_at")
        val mediaConnections = DSL.arrayAggDistinct(INVENTORY_ENTRY.ACCOUNT_ID).`as`("connection_ids")
        val recency =
            DSL
                .select(recentMediaId, recentAddedAt, mediaConnections)
                .from(INVENTORY_ENTRY)
                .join(INVENTORY_SYNC)
                .on(INVENTORY_SYNC.ACCOUNT_ID.eq(INVENTORY_ENTRY.ACCOUNT_ID))
                .join(LINKED_ACCOUNT)
                .on(LINKED_ACCOUNT.ID.eq(INVENTORY_ENTRY.ACCOUNT_ID))
                .join(ENTRY_IDENTIFICATION)
                .on(ENTRY_IDENTIFICATION.ENTRY_ID.eq(INVENTORY_ENTRY.ID))
                .where(
                    LINKED_ACCOUNT.USER_ID
                        .eq(userId)
                        .and(INVENTORY_ENTRY.LAST_SEEN_EPOCH.ge(INVENTORY_SYNC.COMPLETED_EPOCH))
                        .and(connectionFilter),
                ).groupBy(ENTRY_IDENTIFICATION.MEDIA_ID)
                .asTable("recency")
        val joinedMediaId = requireNotNull(recency.field(recentMediaId))
        val joinedAddedAt = requireNotNull(recency.field("recent_added_at", OffsetDateTime::class.java))
        val joinedConnections = requireNotNull(recency.field("connection_ids", Array<UUID>::class.java))
        val watchedMediaId = WATCH_STATUS.MEDIA_ID.`as`("watched_media_id")
        val lastWatchedAt = DSL.max(WATCH_STATUS.WATCHED_AT).`as`("last_watched_at")
        val watchedSubquery =
            DSL
                .select(watchedMediaId, lastWatchedAt)
                .from(WATCH_STATUS)
                .join(LINKED_ACCOUNT)
                .on(LINKED_ACCOUNT.ID.eq(WATCH_STATUS.ACCOUNT_ID))
                .where(
                    LINKED_ACCOUNT.USER_ID
                        .eq(userId)
                        .and(WATCH_STATUS.STATUS.eq(WATCHED_STATUS)),
                ).groupBy(WATCH_STATUS.MEDIA_ID)
                .asTable("watched_media")
        val joinedWatchedMediaId = requireNotNull(watchedSubquery.field(watchedMediaId))
        val joinedWatchedAt = requireNotNull(watchedSubquery.field("last_watched_at", OffsetDateTime::class.java))
        val watchedCondition =
            when (watched) {
                MediaWatchedFilter.ALL -> DSL.trueCondition()
                MediaWatchedFilter.WATCHED -> joinedWatchedMediaId.isNotNull
                MediaWatchedFilter.UNWATCHED -> joinedWatchedMediaId.isNull
            }
        val lowerTitle = DSL.lower(MEDIA.TITLE)
        val seekCondition =
            if (cursor.isNullOrBlank()) {
                DSL.trueCondition()
            } else {
                when (sort) {
                    MediaSort.TITLE -> {
                        val decoded = CursorCodec.decodeTitle(cursor)
                        lowerTitle.gt(decoded.titleKey).or(lowerTitle.eq(decoded.titleKey).and(MEDIA.ID.gt(decoded.id)))
                    }

                    MediaSort.RECENT -> {
                        val decoded = CursorCodec.decodeRecent(cursor)
                        joinedAddedAt
                            .lt(decoded.addedAt)
                            .or(joinedAddedAt.eq(decoded.addedAt).and(MEDIA.ID.gt(decoded.id)))
                    }
                }
            }
        val order =
            when (sort) {
                MediaSort.TITLE -> lowerTitle.asc()
                MediaSort.RECENT -> joinedAddedAt.desc()
            }
        val rows =
            dsl
                .select(
                    MEDIA.ID,
                    MEDIA.TYPE,
                    MEDIA.TITLE,
                    MEDIA.BACKDROP_URL,
                    MEDIA.YOUTUBE_TRAILER_KEY,
                    MEDIA.RELEASED_DATE,
                    MEDIA.RUNTIME_MINUTES,
                    MEDIA.GENRES,
                    joinedAddedAt,
                    joinedConnections,
                    joinedWatchedMediaId,
                    joinedWatchedAt,
                ).from(MEDIA)
                .join(recency)
                .on(joinedMediaId.eq(MEDIA.ID))
                .leftJoin(watchedSubquery)
                .on(joinedWatchedMediaId.eq(MEDIA.ID))
                .where(MEDIA.TYPE.eq(type.name))
                .and(MEDIA.TITLE.containsIgnoreCase(search))
                .and(watchedCondition)
                .and(seekCondition)
                .orderBy(order, MEDIA.ID.asc())
                .limit(limit + 1)
                .fetch()
        return CursorPage.fromLimitPlusOne(
            rows = rows,
            limit = limit,
            transform = { row ->
                Media(
                    id = requireNotNull(row[MEDIA.ID]),
                    type = MediaType.valueOf(requireNotNull(row[MEDIA.TYPE])),
                    title = requireNotNull(row[MEDIA.TITLE]),
                    backdropUrl = row[MEDIA.BACKDROP_URL]?.let(URI::create),
                    youtubeTrailerKey = row[MEDIA.YOUTUBE_TRAILER_KEY],
                    connectionIds = row[joinedConnections]?.filterNotNull()?.sorted()?.toSet() ?: emptySet(),
                    watched = row[joinedWatchedMediaId] != null,
                    watchedAt = row[joinedWatchedAt],
                    releasedDate = row[MEDIA.RELEASED_DATE],
                    runtimeMinutes = row[MEDIA.RUNTIME_MINUTES],
                    genres = row[MEDIA.GENRES]?.filterNotNull() ?: emptyList(),
                )
            },
            cursorOf = { last ->
                val lastId = requireNotNull(last[MEDIA.ID])
                when (sort) {
                    MediaSort.TITLE -> CursorCodec.encode(
                        MediaCursor.Title(requireNotNull(last[MEDIA.TITLE]).lowercase(), lastId),
                    )

                    MediaSort.RECENT -> CursorCodec.encode(
                        MediaCursor.Recent(requireNotNull(last[joinedAddedAt]), lastId),
                    )
                }
            },
        )
    }

    fun get(userId: UUID, mediaId: UUID): Media {
        val mediaConnections = DSL.arrayAggDistinct(INVENTORY_ENTRY.ACCOUNT_ID).`as`("connection_ids")
        val watchedMediaId = WATCH_STATUS.MEDIA_ID.`as`("watched_media_id")
        val lastWatchedAt = DSL.max(WATCH_STATUS.WATCHED_AT).`as`("last_watched_at")
        val watchedSubquery =
            DSL
                .select(watchedMediaId, lastWatchedAt)
                .from(WATCH_STATUS)
                .join(LINKED_ACCOUNT)
                .on(LINKED_ACCOUNT.ID.eq(WATCH_STATUS.ACCOUNT_ID))
                .where(
                    LINKED_ACCOUNT.USER_ID
                        .eq(userId)
                        .and(WATCH_STATUS.STATUS.eq(WATCHED_STATUS)),
                ).groupBy(WATCH_STATUS.MEDIA_ID)
                .asTable("watched_media")
        val joinedWatchedMediaId = requireNotNull(watchedSubquery.field(watchedMediaId))
        val joinedWatchedAt = requireNotNull(watchedSubquery.field("last_watched_at", OffsetDateTime::class.java))
        val row =
            dsl
                .select(
                    MEDIA.ID,
                    MEDIA.TYPE,
                    MEDIA.TITLE,
                    MEDIA.BACKDROP_URL,
                    MEDIA.YOUTUBE_TRAILER_KEY,
                    MEDIA.RELEASED_DATE,
                    MEDIA.RUNTIME_MINUTES,
                    MEDIA.GENRES,
                    mediaConnections,
                    joinedWatchedMediaId,
                    joinedWatchedAt,
                ).from(MEDIA)
                .join(ENTRY_IDENTIFICATION)
                .on(ENTRY_IDENTIFICATION.MEDIA_ID.eq(MEDIA.ID))
                .join(INVENTORY_ENTRY)
                .on(INVENTORY_ENTRY.ID.eq(ENTRY_IDENTIFICATION.ENTRY_ID))
                .join(INVENTORY_SYNC)
                .on(INVENTORY_SYNC.ACCOUNT_ID.eq(INVENTORY_ENTRY.ACCOUNT_ID))
                .join(LINKED_ACCOUNT)
                .on(LINKED_ACCOUNT.ID.eq(INVENTORY_ENTRY.ACCOUNT_ID))
                .leftJoin(watchedSubquery)
                .on(joinedWatchedMediaId.eq(MEDIA.ID))
                .where(
                    MEDIA.ID
                        .eq(mediaId)
                        .and(LINKED_ACCOUNT.USER_ID.eq(userId))
                        .and(INVENTORY_ENTRY.LAST_SEEN_EPOCH.ge(INVENTORY_SYNC.COMPLETED_EPOCH)),
                ).groupBy(
                    MEDIA.ID,
                    MEDIA.TYPE,
                    MEDIA.TITLE,
                    MEDIA.BACKDROP_URL,
                    MEDIA.YOUTUBE_TRAILER_KEY,
                    MEDIA.RELEASED_DATE,
                    MEDIA.RUNTIME_MINUTES,
                    MEDIA.GENRES,
                    joinedWatchedMediaId,
                    joinedWatchedAt,
                ).fetchOne() ?: throw MediaNotFound()
        return Media(
            id = requireNotNull(row[MEDIA.ID]),
            type = MediaType.valueOf(requireNotNull(row[MEDIA.TYPE])),
            title = requireNotNull(row[MEDIA.TITLE]),
            backdropUrl = row[MEDIA.BACKDROP_URL]?.let(URI::create),
            youtubeTrailerKey = row[MEDIA.YOUTUBE_TRAILER_KEY],
            connectionIds = row[mediaConnections]?.filterNotNull()?.sorted()?.toSet() ?: emptySet(),
            watched = row[joinedWatchedMediaId] != null,
            watchedAt = row[joinedWatchedAt],
            releasedDate = row[MEDIA.RELEASED_DATE],
            runtimeMinutes = row[MEDIA.RUNTIME_MINUTES],
            genres = row[MEDIA.GENRES]?.filterNotNull() ?: emptyList(),
        )
    }

    /** Hot-path query for identified entries of a single movie — only joins entry, identification, and connection. */
    fun entriesForMedia(
        userId: UUID,
        mediaId: UUID,
        cursor: String?,
        limit: Int,
        connectionIds: Set<UUID> = emptySet(),
    ): CursorPage<MediaEntry> {
        val connectionFilter = connectionCondition(userId, connectionIds)
        val seekCondition = entrySeekCondition(cursor)
        val rows =
            dsl
                .select(
                    INVENTORY_ENTRY.ID,
                    INVENTORY_ENTRY.ACCOUNT_ID,
                    INVENTORY_ENTRY.NAME,
                    INVENTORY_ENTRY.SIZE_BYTES,
                    ENTRY_IDENTIFICATION.VIDEO_RESOLUTION,
                ).from(INVENTORY_ENTRY)
                .join(INVENTORY_SYNC)
                .on(INVENTORY_SYNC.ACCOUNT_ID.eq(INVENTORY_ENTRY.ACCOUNT_ID))
                .join(LINKED_ACCOUNT)
                .on(LINKED_ACCOUNT.ID.eq(INVENTORY_ENTRY.ACCOUNT_ID))
                .join(ENTRY_IDENTIFICATION)
                .on(ENTRY_IDENTIFICATION.ENTRY_ID.eq(INVENTORY_ENTRY.ID))
                .where(
                    LINKED_ACCOUNT.USER_ID
                        .eq(userId)
                        .and(ENTRY_IDENTIFICATION.MEDIA_ID.eq(mediaId))
                        .and(INVENTORY_ENTRY.LAST_SEEN_EPOCH.ge(INVENTORY_SYNC.COMPLETED_EPOCH))
                        .and(connectionFilter)
                        .and(seekCondition),
                ).orderBy(INVENTORY_ENTRY.SIZE_BYTES.desc(), INVENTORY_ENTRY.ID.asc())
                .limit(limit + 1)
                .fetch { row ->
                    MediaEntry(
                        id = requireNotNull(row[INVENTORY_ENTRY.ID]),
                        connectionId = requireNotNull(row[INVENTORY_ENTRY.ACCOUNT_ID]),
                        name = requireNotNull(row[INVENTORY_ENTRY.NAME]),
                        sizeBytes = requireNotNull(row[INVENTORY_ENTRY.SIZE_BYTES]),
                        videoResolution = row[ENTRY_IDENTIFICATION.VIDEO_RESOLUTION],
                    )
                }
        return CursorPage.fromLimitPlusOne(
            rows = rows,
            limit = limit,
            transform = { it },
            cursorOf = { last -> CursorCodec.encode(MediaCursor.Entry(last.sizeBytes, last.id)) },
        )
    }

    private fun connectionCondition(userId: UUID, connectionIds: Set<UUID>): Condition {
        if (connectionIds.isEmpty()) {
            return DSL.trueCondition()
        }
        val ownedCount =
            dsl
                .selectCount()
                .from(LINKED_ACCOUNT)
                .where(
                    LINKED_ACCOUNT.ID
                        .`in`(connectionIds)
                        .and(LINKED_ACCOUNT.USER_ID.eq(userId)),
                ).fetchOne(0, Int::class.java) ?: 0
        if (ownedCount != connectionIds.size) {
            throw MediaConnectionNotFound()
        }
        return INVENTORY_ENTRY.ACCOUNT_ID.`in`(connectionIds)
    }

    private fun entrySeekCondition(cursor: String?): Condition = if (cursor.isNullOrBlank()) {
        DSL.trueCondition()
    } else {
        val decoded = CursorCodec.decodeEntry(cursor)
        INVENTORY_ENTRY.SIZE_BYTES
            .lt(decoded.sizeBytes)
            .or(INVENTORY_ENTRY.SIZE_BYTES.eq(decoded.sizeBytes).and(INVENTORY_ENTRY.ID.gt(decoded.id)))
    }
}
