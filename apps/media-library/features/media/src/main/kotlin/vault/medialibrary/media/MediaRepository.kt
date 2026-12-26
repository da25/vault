package vault.medialibrary.media

import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Repository
import vault.medialibrary.CursorPage
import vault.medialibrary.DomainException
import vault.medialibrary.UserLibraryLookup
import vault.medialibrary.UserLibraryMatches
import vault.medialibrary.jooq.tables.references.DEBRID_CONNECTION
import vault.medialibrary.jooq.tables.references.DEBRID_ENTRY
import vault.medialibrary.jooq.tables.references.ENTRY_IDENTIFICATION
import vault.medialibrary.jooq.tables.references.MEDIA
import vault.medialibrary.jooq.tables.references.SERVICE_CONNECTION
import java.net.URI
import java.time.OffsetDateTime
import java.util.UUID

enum class MediaSort { RECENT, TITLE }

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
    override fun findMovies(userId: UUID, tmdbIds: Set<Long>, imdbIds: Set<String>): UserLibraryMatches {
        if (tmdbIds.isEmpty() && imdbIds.isEmpty()) {
            return UserLibraryMatches()
        }
        val idMatch =
            when {
                tmdbIds.isNotEmpty() && imdbIds.isNotEmpty() ->
                    MEDIA.TMDB_ID.`in`(tmdbIds).or(MEDIA.IMDB_ID.`in`(imdbIds))

                tmdbIds.isNotEmpty() -> MEDIA.TMDB_ID.`in`(tmdbIds)

                else -> MEDIA.IMDB_ID.`in`(imdbIds)
            }
        val rows =
            dsl
                .selectDistinct(MEDIA.ID, MEDIA.TMDB_ID, MEDIA.IMDB_ID)
                .from(MEDIA)
                .join(ENTRY_IDENTIFICATION)
                .on(ENTRY_IDENTIFICATION.MEDIA_ID.eq(MEDIA.ID))
                .join(DEBRID_ENTRY)
                .on(DEBRID_ENTRY.ID.eq(ENTRY_IDENTIFICATION.ENTRY_ID))
                .join(DEBRID_CONNECTION)
                .on(DEBRID_CONNECTION.ID.eq(DEBRID_ENTRY.CONNECTION_ID))
                .join(SERVICE_CONNECTION)
                .on(SERVICE_CONNECTION.ID.eq(DEBRID_ENTRY.CONNECTION_ID))
                .where(
                    SERVICE_CONNECTION.USER_ID
                        .eq(userId)
                        .and(DEBRID_ENTRY.LAST_SEEN_EPOCH.ge(DEBRID_CONNECTION.COMPLETED_EPOCH))
                        .and(MEDIA.TYPE.eq(MediaType.movie.name))
                        .and(idMatch),
                ).fetch()
        val byTmdbId = mutableMapOf<Long, UUID>()
        val byImdbId = mutableMapOf<String, UUID>()
        for (row in rows) {
            val mediaId = requireNotNull(row[MEDIA.ID])
            row[MEDIA.TMDB_ID]?.let { byTmdbId[it] = mediaId }
            row[MEDIA.IMDB_ID]?.let { byImdbId[it] = mediaId }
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
    ): CursorPage<Media> {
        val connectionFilter = connectionCondition(userId, connectionIds)
        val recentMediaId = ENTRY_IDENTIFICATION.MEDIA_ID.`as`("media_id")
        val recentAddedAt = DSL.max(DEBRID_ENTRY.ADDED_AT).`as`("recent_added_at")
        val mediaConnections = DSL.arrayAggDistinct(DEBRID_ENTRY.CONNECTION_ID).`as`("connection_ids")
        val recency =
            DSL
                .select(recentMediaId, recentAddedAt, mediaConnections)
                .from(DEBRID_ENTRY)
                .join(DEBRID_CONNECTION)
                .on(DEBRID_CONNECTION.ID.eq(DEBRID_ENTRY.CONNECTION_ID))
                .join(SERVICE_CONNECTION)
                .on(SERVICE_CONNECTION.ID.eq(DEBRID_ENTRY.CONNECTION_ID))
                .join(ENTRY_IDENTIFICATION)
                .on(ENTRY_IDENTIFICATION.ENTRY_ID.eq(DEBRID_ENTRY.ID))
                .where(
                    SERVICE_CONNECTION.USER_ID
                        .eq(userId)
                        .and(DEBRID_ENTRY.LAST_SEEN_EPOCH.ge(DEBRID_CONNECTION.COMPLETED_EPOCH))
                        .and(connectionFilter),
                ).groupBy(ENTRY_IDENTIFICATION.MEDIA_ID)
                .asTable("recency")
        val joinedMediaId = requireNotNull(recency.field(recentMediaId))
        val joinedAddedAt = requireNotNull(recency.field("recent_added_at", OffsetDateTime::class.java))
        val joinedConnections = requireNotNull(recency.field("connection_ids", Array<UUID>::class.java))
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
                    joinedAddedAt,
                    joinedConnections,
                ).from(MEDIA)
                .join(recency)
                .on(joinedMediaId.eq(MEDIA.ID))
                .where(MEDIA.TYPE.eq(type.name))
                .and(MEDIA.TITLE.containsIgnoreCase(search))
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
        val mediaConnections = DSL.arrayAggDistinct(DEBRID_ENTRY.CONNECTION_ID).`as`("connection_ids")
        val row =
            dsl
                .select(
                    MEDIA.ID,
                    MEDIA.TYPE,
                    MEDIA.TITLE,
                    MEDIA.BACKDROP_URL,
                    MEDIA.YOUTUBE_TRAILER_KEY,
                    mediaConnections,
                ).from(MEDIA)
                .join(ENTRY_IDENTIFICATION)
                .on(ENTRY_IDENTIFICATION.MEDIA_ID.eq(MEDIA.ID))
                .join(DEBRID_ENTRY)
                .on(DEBRID_ENTRY.ID.eq(ENTRY_IDENTIFICATION.ENTRY_ID))
                .join(DEBRID_CONNECTION)
                .on(DEBRID_CONNECTION.ID.eq(DEBRID_ENTRY.CONNECTION_ID))
                .join(SERVICE_CONNECTION)
                .on(SERVICE_CONNECTION.ID.eq(DEBRID_ENTRY.CONNECTION_ID))
                .where(
                    MEDIA.ID
                        .eq(mediaId)
                        .and(SERVICE_CONNECTION.USER_ID.eq(userId))
                        .and(DEBRID_ENTRY.LAST_SEEN_EPOCH.ge(DEBRID_CONNECTION.COMPLETED_EPOCH)),
                ).groupBy(MEDIA.ID, MEDIA.TYPE, MEDIA.TITLE, MEDIA.BACKDROP_URL, MEDIA.YOUTUBE_TRAILER_KEY)
                .fetchOne() ?: throw MediaNotFound()
        return Media(
            id = requireNotNull(row[MEDIA.ID]),
            type = MediaType.valueOf(requireNotNull(row[MEDIA.TYPE])),
            title = requireNotNull(row[MEDIA.TITLE]),
            backdropUrl = row[MEDIA.BACKDROP_URL]?.let(URI::create),
            youtubeTrailerKey = row[MEDIA.YOUTUBE_TRAILER_KEY],
            connectionIds = row[mediaConnections]?.filterNotNull()?.sorted()?.toSet() ?: emptySet(),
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
                    DEBRID_ENTRY.ID,
                    DEBRID_ENTRY.CONNECTION_ID,
                    DEBRID_ENTRY.NAME,
                    DEBRID_ENTRY.SIZE_BYTES,
                    ENTRY_IDENTIFICATION.VIDEO_RESOLUTION,
                ).from(DEBRID_ENTRY)
                .join(DEBRID_CONNECTION)
                .on(DEBRID_CONNECTION.ID.eq(DEBRID_ENTRY.CONNECTION_ID))
                .join(SERVICE_CONNECTION)
                .on(SERVICE_CONNECTION.ID.eq(DEBRID_ENTRY.CONNECTION_ID))
                .join(ENTRY_IDENTIFICATION)
                .on(ENTRY_IDENTIFICATION.ENTRY_ID.eq(DEBRID_ENTRY.ID))
                .where(
                    SERVICE_CONNECTION.USER_ID
                        .eq(userId)
                        .and(ENTRY_IDENTIFICATION.MEDIA_ID.eq(mediaId))
                        .and(DEBRID_ENTRY.LAST_SEEN_EPOCH.ge(DEBRID_CONNECTION.COMPLETED_EPOCH))
                        .and(connectionFilter)
                        .and(seekCondition),
                ).orderBy(DEBRID_ENTRY.SIZE_BYTES.desc(), DEBRID_ENTRY.ID.asc())
                .limit(limit + 1)
                .fetch { row ->
                    MediaEntry(
                        id = requireNotNull(row[DEBRID_ENTRY.ID]),
                        connectionId = requireNotNull(row[DEBRID_ENTRY.CONNECTION_ID]),
                        name = requireNotNull(row[DEBRID_ENTRY.NAME]),
                        sizeBytes = requireNotNull(row[DEBRID_ENTRY.SIZE_BYTES]),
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
                .from(SERVICE_CONNECTION)
                .where(
                    SERVICE_CONNECTION.ID
                        .`in`(connectionIds)
                        .and(SERVICE_CONNECTION.USER_ID.eq(userId)),
                ).fetchOne(0, Int::class.java) ?: 0
        if (ownedCount != connectionIds.size) {
            throw MediaConnectionNotFound()
        }
        return DEBRID_ENTRY.CONNECTION_ID.`in`(connectionIds)
    }

    private fun entrySeekCondition(cursor: String?): Condition = if (cursor.isNullOrBlank()) {
        DSL.trueCondition()
    } else {
        val decoded = CursorCodec.decodeEntry(cursor)
        DEBRID_ENTRY.SIZE_BYTES
            .lt(decoded.sizeBytes)
            .or(DEBRID_ENTRY.SIZE_BYTES.eq(decoded.sizeBytes).and(DEBRID_ENTRY.ID.gt(decoded.id)))
    }
}
