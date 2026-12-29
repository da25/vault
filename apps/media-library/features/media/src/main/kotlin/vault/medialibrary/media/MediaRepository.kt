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
import vault.medialibrary.WatchStatus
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
private const val PLAN_TO_WATCH_STATUS = "plan_to_watch"
private const val DROPPED_STATUS = "dropped"

enum class MediaSort { RECENT, TITLE }

enum class MediaWatchedFilter { ALL, UNWATCHED, WATCHED }

@Suppress("EnumEntryName")
enum class MediaType { movie, }

class MediaNotFound : DomainException(HttpStatus.NOT_FOUND, "Media not found")

class MediaConnectionNotFound : DomainException(HttpStatus.NOT_FOUND, "Connection not found")

data class MediaExternalIds(
    val simklId: Long? = null,
    val simklSlug: String? = null,
    val simklUrl: URI? = null,
    val tmdbId: Long? = null,
    val imdbId: String? = null,
)

data class Media(
    val id: UUID,
    val type: MediaType,
    val title: String,
    val backdropUrl: URI?,
    val logoUrl: URI? = null,
    val youtubeTrailerKey: String?,
    val connectionIds: Set<UUID>,
    val watchStatus: WatchStatus = WatchStatus.NONE,
    val watched: Boolean = false,
    val watchedAt: OffsetDateTime? = null,
    val releasedDate: LocalDate? = null,
    val runtimeMinutes: Int? = null,
    val genres: List<String> = emptyList(),
)

data class MediaDetail(
    val id: UUID,
    val type: MediaType,
    val title: String,
    val year: Int? = null,
    val overview: String? = null,
    val director: String? = null,
    val certification: String? = null,
    val releasedDate: LocalDate? = null,
    val runtimeMinutes: Int? = null,
    val genres: List<String> = emptyList(),
    val backdropUrl: URI? = null,
    val posterUrl: URI? = null,
    val logoUrl: URI? = null,
    val youtubeTrailerKey: String? = null,
    val watchStatus: WatchStatus = WatchStatus.NONE,
    val watched: Boolean = false,
    val watchedAt: OffsetDateTime? = null,
    val externalIds: MediaExternalIds = MediaExternalIds(),
    val entries: List<MediaEntry> = emptyList(),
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
        val statusMediaId = WATCH_STATUS.MEDIA_ID.`as`("status_media_id")
        val statusArray = DSL.arrayAggDistinct(WATCH_STATUS.STATUS).`as`("watch_statuses")
        val isWatchedField = DSL.boolOr(WATCH_STATUS.STATUS.eq(WATCHED_STATUS)).`as`("is_watched")
        val lastWatchedAt =
            DSL
                .max(DSL.`when`(WATCH_STATUS.STATUS.eq(WATCHED_STATUS), WATCH_STATUS.WATCHED_AT))
                .`as`("last_watched_at")
        val watchStatusSubquery =
            DSL
                .select(statusMediaId, statusArray, isWatchedField, lastWatchedAt)
                .from(WATCH_STATUS)
                .join(LINKED_ACCOUNT)
                .on(LINKED_ACCOUNT.ID.eq(WATCH_STATUS.ACCOUNT_ID))
                .where(LINKED_ACCOUNT.USER_ID.eq(userId))
                .groupBy(WATCH_STATUS.MEDIA_ID)
                .asTable("user_watch_status")
        val joinedStatusMediaId = requireNotNull(watchStatusSubquery.field(statusMediaId))
        val joinedStatuses = requireNotNull(watchStatusSubquery.field("watch_statuses", Array<String>::class.java))
        val joinedIsWatched = requireNotNull(watchStatusSubquery.field("is_watched", Boolean::class.java))
        val joinedWatchedAt = requireNotNull(watchStatusSubquery.field("last_watched_at", OffsetDateTime::class.java))
        val watchedCondition =
            when (watched) {
                MediaWatchedFilter.ALL -> DSL.trueCondition()
                MediaWatchedFilter.WATCHED -> joinedIsWatched.isTrue
                MediaWatchedFilter.UNWATCHED -> joinedIsWatched.isNull.or(joinedIsWatched.isFalse)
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
                    MEDIA.LOGO_URL,
                    MEDIA.YOUTUBE_TRAILER_KEY,
                    MEDIA.RELEASED_DATE,
                    MEDIA.RUNTIME_MINUTES,
                    MEDIA.GENRES,
                    joinedAddedAt,
                    joinedConnections,
                    joinedStatuses,
                    joinedWatchedAt,
                ).from(MEDIA)
                .join(recency)
                .on(joinedMediaId.eq(MEDIA.ID))
                .leftJoin(watchStatusSubquery)
                .on(joinedStatusMediaId.eq(MEDIA.ID))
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
                val resolvedStatus = resolveWatchStatus(row[joinedStatuses]?.filterNotNull()?.toSet().orEmpty())
                Media(
                    id = requireNotNull(row[MEDIA.ID]),
                    type = MediaType.valueOf(requireNotNull(row[MEDIA.TYPE])),
                    title = requireNotNull(row[MEDIA.TITLE]),
                    backdropUrl = row[MEDIA.BACKDROP_URL]?.let(URI::create),
                    logoUrl = row[MEDIA.LOGO_URL]?.let(URI::create),
                    youtubeTrailerKey = row[MEDIA.YOUTUBE_TRAILER_KEY],
                    connectionIds = row[joinedConnections]?.filterNotNull()?.sorted()?.toSet() ?: emptySet(),
                    watchStatus = resolvedStatus,
                    watched = resolvedStatus == WatchStatus.WATCHED,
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

    fun get(userId: UUID, mediaId: UUID): MediaDetail {
        val row =
            dsl
                .select(
                    MEDIA.ID,
                    MEDIA.TYPE,
                    MEDIA.TITLE,
                    MEDIA.YEAR,
                    MEDIA.OVERVIEW,
                    MEDIA.DIRECTOR,
                    MEDIA.CERTIFICATION,
                    MEDIA.RELEASED_DATE,
                    MEDIA.RUNTIME_MINUTES,
                    MEDIA.GENRES,
                    MEDIA.BACKDROP_URL,
                    MEDIA.POSTER_URL,
                    MEDIA.LOGO_URL,
                    MEDIA.YOUTUBE_TRAILER_KEY,
                ).from(MEDIA)
                .where(MEDIA.ID.eq(mediaId))
                .fetchOne() ?: throw MediaNotFound()

        val externalIds = loadExternalIds(mediaId)
        val (watchStatus, watchedAt) = loadWatchStatus(userId, mediaId)
        val entries = loadActiveEntries(userId, mediaId)

        return MediaDetail(
            id = requireNotNull(row[MEDIA.ID]),
            type = MediaType.valueOf(requireNotNull(row[MEDIA.TYPE])),
            title = requireNotNull(row[MEDIA.TITLE]),
            year = row[MEDIA.YEAR],
            overview = row[MEDIA.OVERVIEW],
            director = row[MEDIA.DIRECTOR],
            certification = row[MEDIA.CERTIFICATION],
            releasedDate = row[MEDIA.RELEASED_DATE],
            runtimeMinutes = row[MEDIA.RUNTIME_MINUTES],
            genres = row[MEDIA.GENRES]?.filterNotNull() ?: emptyList(),
            backdropUrl = row[MEDIA.BACKDROP_URL]?.let(URI::create),
            posterUrl = row[MEDIA.POSTER_URL]?.let(URI::create),
            logoUrl = row[MEDIA.LOGO_URL]?.let(URI::create),
            youtubeTrailerKey = row[MEDIA.YOUTUBE_TRAILER_KEY],
            watchStatus = watchStatus,
            watched = watchStatus == WatchStatus.WATCHED,
            watchedAt = watchedAt,
            externalIds = externalIds,
            entries = entries,
        )
    }

    fun findExternalIds(mediaId: UUID): MediaExternalIds? {
        val exists =
            dsl
                .fetchExists(
                    dsl
                        .selectOne()
                        .from(MEDIA)
                        .where(MEDIA.ID.eq(mediaId)),
                )
        if (!exists) {
            return null
        }
        return loadExternalIds(mediaId)
    }

    private fun loadExternalIds(mediaId: UUID): MediaExternalIds {
        val rows =
            dsl
                .select(
                    MEDIA_EXTERNAL_ID.SOURCE,
                    MEDIA_EXTERNAL_ID.EXTERNAL_ID,
                    MEDIA_EXTERNAL_ID.SLUG,
                ).from(MEDIA_EXTERNAL_ID)
                .where(MEDIA_EXTERNAL_ID.MEDIA_ID.eq(mediaId))
                .fetch()
        var simklId: Long? = null
        var simklSlug: String? = null
        var tmdbId: Long? = null
        var imdbId: String? = null
        for (r in rows) {
            val source = r[MEDIA_EXTERNAL_ID.SOURCE]?.lowercase()
            val extId = r[MEDIA_EXTERNAL_ID.EXTERNAL_ID]?.trim()
            when (source) {
                MediaMetadataSources.SIMKL -> {
                    simklId = extId?.toLongOrNull()
                    simklSlug = r[MEDIA_EXTERNAL_ID.SLUG]?.trim()?.takeIf { it.isNotEmpty() }
                }

                MediaMetadataSources.TMDB -> {
                    tmdbId = extId?.toLongOrNull()
                }

                MediaMetadataSources.IMDB -> {
                    imdbId = extId?.takeIf { it.isNotEmpty() }
                }
            }
        }
        val simklUrl =
            simklId?.let { id ->
                if (simklSlug != null) {
                    URI.create("https://simkl.com/movies/$id/$simklSlug")
                } else {
                    URI.create("https://simkl.com/movies/$id")
                }
            }
        return MediaExternalIds(
            simklId = simklId,
            simklSlug = simklSlug,
            simklUrl = simklUrl,
            tmdbId = tmdbId,
            imdbId = imdbId,
        )
    }

    private fun loadWatchStatus(userId: UUID, mediaId: UUID): Pair<WatchStatus, OffsetDateTime?> {
        val rows =
            dsl
                .select(WATCH_STATUS.STATUS, WATCH_STATUS.WATCHED_AT)
                .from(WATCH_STATUS)
                .join(LINKED_ACCOUNT)
                .on(LINKED_ACCOUNT.ID.eq(WATCH_STATUS.ACCOUNT_ID))
                .where(
                    LINKED_ACCOUNT.USER_ID
                        .eq(userId)
                        .and(WATCH_STATUS.MEDIA_ID.eq(mediaId)),
                ).fetch()
        if (rows.isEmpty()) {
            return WatchStatus.NONE to null
        }
        val statuses = rows.mapNotNull { it[WATCH_STATUS.STATUS] }.toSet()
        val resolvedStatus = resolveWatchStatus(statuses)
        val latestWatchedAt =
            rows
                .filter { it[WATCH_STATUS.STATUS] == WATCHED_STATUS }
                .mapNotNull { it[WATCH_STATUS.WATCHED_AT] }
                .maxOrNull()
        return resolvedStatus to latestWatchedAt
    }

    private fun resolveWatchStatus(statuses: Set<String>): WatchStatus =
        when {
            WATCHED_STATUS in statuses -> WatchStatus.WATCHED
            PLAN_TO_WATCH_STATUS in statuses -> WatchStatus.PLAN_TO_WATCH
            DROPPED_STATUS in statuses -> WatchStatus.DROPPED
            else -> WatchStatus.NONE
        }

    private fun loadActiveEntries(userId: UUID, mediaId: UUID): List<MediaEntry> {
        val entries =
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
                        .and(INVENTORY_ENTRY.LAST_SEEN_EPOCH.ge(INVENTORY_SYNC.COMPLETED_EPOCH)),
                ).orderBy(INVENTORY_ENTRY.SIZE_BYTES.desc(), INVENTORY_ENTRY.ID.asc())
                .fetch { row ->
                    MediaEntry(
                        id = requireNotNull(row[INVENTORY_ENTRY.ID]),
                        connectionId = requireNotNull(row[INVENTORY_ENTRY.ACCOUNT_ID]),
                        name = requireNotNull(row[INVENTORY_ENTRY.NAME]),
                        sizeBytes = requireNotNull(row[INVENTORY_ENTRY.SIZE_BYTES]),
                        videoResolution = row[ENTRY_IDENTIFICATION.VIDEO_RESOLUTION],
                    )
                }
        return entries.sortedWith(
            compareBy<MediaEntry> { resolutionRank(it.videoResolution) }
                .thenByDescending { it.sizeBytes }
                .thenBy { it.id },
        )
    }

    private fun resolutionRank(videoResolution: String?): Int {
        val normalized = videoResolution?.lowercase() ?: return 3
        return when {
            "2160" in normalized || "4k" in normalized -> 0
            "1080" in normalized -> 1
            "720" in normalized -> 2
            else -> 3
        }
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
