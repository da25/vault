package vault.medialibrary.media

import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.stereotype.Repository
import vault.medialibrary.jooq.tables.references.DEBRID_ENTRY
import vault.medialibrary.jooq.tables.references.ENTRY_IDENTIFICATION
import vault.medialibrary.jooq.tables.references.MEDIA
import vault.medialibrary.jooq.tables.references.SERVICE_CONNECTION
import java.time.OffsetDateTime
import java.util.UUID

enum class MediaSort { RECENT, TITLE }

data class MediaSummary(
    val id: UUID,
    val type: String,
    val title: String,
    val backdropUrl: String?,
    val youtubeTrailerKey: String?,
)

data class EntrySummary(
    val id: UUID,
    val name: String,
    val sizeBytes: Long,
    val videoResolution: String?,
)

@Repository
class MediaRepository(private val dsl: DSLContext) {
    fun list(
        userId: UUID,
        type: String,
        sort: MediaSort,
        search: String,
        cursor: String?,
        limit: Int,
    ): CursorPage<MediaSummary> {
        val recentMediaId = ENTRY_IDENTIFICATION.MEDIA_ID.`as`("media_id")
        val recentAddedAt = DSL.max(DEBRID_ENTRY.ADDED_AT).`as`("recent_added_at")
        val recency =
            DSL
                .select(recentMediaId, recentAddedAt)
                .from(DEBRID_ENTRY)
                .join(SERVICE_CONNECTION)
                .on(SERVICE_CONNECTION.ID.eq(DEBRID_ENTRY.CONNECTION_ID))
                .join(ENTRY_IDENTIFICATION)
                .on(ENTRY_IDENTIFICATION.ENTRY_ID.eq(DEBRID_ENTRY.ID))
                .where(SERVICE_CONNECTION.USER_ID.eq(userId))
                .groupBy(ENTRY_IDENTIFICATION.MEDIA_ID)
                .asTable("recency")
        val joinedMediaId = requireNotNull(recency.field(recentMediaId))
        val joinedAddedAt = requireNotNull(recency.field("recent_added_at", OffsetDateTime::class.java))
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
                ).from(MEDIA)
                .join(recency)
                .on(joinedMediaId.eq(MEDIA.ID))
                .where(MEDIA.TYPE.eq(type))
                .and(MEDIA.TITLE.containsIgnoreCase(search))
                .and(seekCondition)
                .orderBy(order, MEDIA.ID.asc())
                .limit(limit + 1)
                .fetch()
        return CursorPage.fromLimitPlusOne(
            rows = rows,
            limit = limit,
            transform = { row ->
                MediaSummary(
                    id = requireNotNull(row[MEDIA.ID]),
                    type = requireNotNull(row[MEDIA.TYPE]),
                    title = requireNotNull(row[MEDIA.TITLE]),
                    backdropUrl = row[MEDIA.BACKDROP_URL],
                    youtubeTrailerKey = row[MEDIA.YOUTUBE_TRAILER_KEY],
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

    /** Hot-path query for identified entries of a single movie — only joins entry, identification, and connection. */
    fun entriesForMedia(userId: UUID, mediaId: UUID, cursor: String?, limit: Int): CursorPage<EntrySummary> {
        val seekCondition = entrySeekCondition(cursor)
        val rows =
            dsl
                .select(
                    DEBRID_ENTRY.ID,
                    DEBRID_ENTRY.NAME,
                    DEBRID_ENTRY.SIZE_BYTES,
                    ENTRY_IDENTIFICATION.VIDEO_RESOLUTION,
                ).from(DEBRID_ENTRY)
                .join(SERVICE_CONNECTION)
                .on(SERVICE_CONNECTION.ID.eq(DEBRID_ENTRY.CONNECTION_ID))
                .join(ENTRY_IDENTIFICATION)
                .on(ENTRY_IDENTIFICATION.ENTRY_ID.eq(DEBRID_ENTRY.ID))
                .where(
                    SERVICE_CONNECTION.USER_ID
                        .eq(userId)
                        .and(ENTRY_IDENTIFICATION.MEDIA_ID.eq(mediaId))
                        .and(seekCondition),
                ).orderBy(DEBRID_ENTRY.SIZE_BYTES.desc(), DEBRID_ENTRY.ID.asc())
                .limit(limit + 1)
                .fetch { row ->
                    EntrySummary(
                        id = requireNotNull(row[DEBRID_ENTRY.ID]),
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

    private fun entrySeekCondition(cursor: String?): Condition = if (cursor.isNullOrBlank()) {
        DSL.trueCondition()
    } else {
        val decoded = CursorCodec.decodeEntry(cursor)
        DEBRID_ENTRY.SIZE_BYTES
            .lt(decoded.sizeBytes)
            .or(DEBRID_ENTRY.SIZE_BYTES.eq(decoded.sizeBytes).and(DEBRID_ENTRY.ID.gt(decoded.id)))
    }
}
