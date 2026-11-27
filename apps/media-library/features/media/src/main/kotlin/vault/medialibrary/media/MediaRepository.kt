package vault.medialibrary.media

import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.stereotype.Repository
import vault.medialibrary.identification.IdentificationStatus
import vault.medialibrary.jooq.tables.references.DEBRID_CONNECTION
import vault.medialibrary.jooq.tables.references.DEBRID_ENTRY
import vault.medialibrary.jooq.tables.references.ENTRY_IDENTIFICATION
import vault.medialibrary.jooq.tables.references.IDENTIFICATION_LEASE
import vault.medialibrary.jooq.tables.references.IDENTIFICATION_OBSERVATION
import vault.medialibrary.jooq.tables.references.MEDIA
import vault.medialibrary.jooq.tables.references.SERVICE_CONNECTION
import java.time.OffsetDateTime
import java.util.UUID

enum class MediaSort { RECENT, TITLE }

data class MediaSummary(
    val id: UUID,
    val type: String,
    val tmdbId: Long,
    val imdbId: String?,
    val title: String,
    val year: Int?,
    val backdropUrl: String?,
    val youtubeTrailerKey: String?,
)

data class EntrySummary(
    val id: UUID,
    val name: String,
    val sizeBytes: Long,
    val videoResolution: String?,
    val identificationStatus: IdentificationStatus,
    val identificationReason: String?,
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
        val recentSubquery =
            DSL
                .select(DSL.max(DEBRID_ENTRY.ADDED_AT))
                .from(DEBRID_ENTRY)
                .join(SERVICE_CONNECTION)
                .on(SERVICE_CONNECTION.ID.eq(DEBRID_ENTRY.CONNECTION_ID))
                .join(ENTRY_IDENTIFICATION)
                .on(ENTRY_IDENTIFICATION.ENTRY_ID.eq(DEBRID_ENTRY.ID))
                .where(
                    SERVICE_CONNECTION.USER_ID
                        .eq(userId)
                        .and(ENTRY_IDENTIFICATION.MEDIA_ID.eq(MEDIA.ID)),
                )
        val recentExpr = recentSubquery.asField<OffsetDateTime>()
        val recentCol = recentExpr.`as`("recent_added_at")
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
                        recentExpr.lt(decoded.addedAt).or(recentExpr.eq(decoded.addedAt).and(MEDIA.ID.gt(decoded.id)))
                    }
                }
            }
        val order =
            when (sort) {
                MediaSort.TITLE -> lowerTitle.asc()
                MediaSort.RECENT -> recentExpr.desc()
            }
        val rows =
            dsl
                .select(
                    MEDIA.ID,
                    MEDIA.TYPE,
                    MEDIA.TMDB_ID,
                    MEDIA.IMDB_ID,
                    MEDIA.TITLE,
                    MEDIA.YEAR,
                    MEDIA.BACKDROP_URL,
                    MEDIA.YOUTUBE_TRAILER_KEY,
                    recentCol,
                ).from(MEDIA)
                .where(DSL.exists(recentSubquery.having(DSL.count().gt(0))))
                .and(MEDIA.TYPE.eq(type))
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
                    tmdbId = requireNotNull(row[MEDIA.TMDB_ID]),
                    imdbId = row[MEDIA.IMDB_ID],
                    title = requireNotNull(row[MEDIA.TITLE]),
                    year = row[MEDIA.YEAR],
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
                        MediaCursor.Recent(requireNotNull(last[recentCol]), lastId),
                    )
                }
            },
        )
    }

    fun entriesForMedia(userId: UUID, mediaId: UUID, cursor: String?, limit: Int): CursorPage<EntrySummary> =
        entries(userId, ENTRY_IDENTIFICATION.MEDIA_ID.eq(mediaId), cursor, limit)

    fun unidentifiedEntries(userId: UUID, cursor: String?, limit: Int): CursorPage<EntrySummary> =
        entries(userId, ENTRY_IDENTIFICATION.ENTRY_ID.isNull, cursor, limit)

    private fun entries(userId: UUID, match: Condition, cursor: String?, limit: Int): CursorPage<EntrySummary> {
        val seekCondition =
            if (cursor.isNullOrBlank()) {
                DSL.trueCondition()
            } else {
                val decoded = CursorCodec.decodeEntry(cursor)
                DEBRID_ENTRY.SIZE_BYTES
                    .lt(decoded.sizeBytes)
                    .or(DEBRID_ENTRY.SIZE_BYTES.eq(decoded.sizeBytes).and(DEBRID_ENTRY.ID.gt(decoded.id)))
            }
        val rows =
            dsl
                .select(
                    DEBRID_ENTRY.ID,
                    DEBRID_ENTRY.NAME,
                    DEBRID_ENTRY.SIZE_BYTES,
                    ENTRY_IDENTIFICATION.VIDEO_RESOLUTION,
                    ENTRY_IDENTIFICATION.ENTRY_ID,
                    IDENTIFICATION_OBSERVATION.STATUS,
                    IDENTIFICATION_OBSERVATION.REASON,
                    DSL
                        .`when`(
                            IDENTIFICATION_LEASE.DEADLINE
                                .gt(DSL.currentOffsetDateTime())
                                .and(IDENTIFICATION_LEASE.SCAN_EPOCH.eq(DEBRID_CONNECTION.SCAN_EPOCH))
                                .and(
                                    IDENTIFICATION_OBSERVATION.AUTHORIZATION_GENERATION.eq(
                                        SERVICE_CONNECTION.AUTHORIZATION_GENERATION,
                                    ),
                                ),
                            true,
                        ).otherwise(false)
                        .`as`("active_identification"),
                ).from(DEBRID_ENTRY)
                .join(SERVICE_CONNECTION)
                .on(SERVICE_CONNECTION.ID.eq(DEBRID_ENTRY.CONNECTION_ID))
                .leftJoin(ENTRY_IDENTIFICATION)
                .on(ENTRY_IDENTIFICATION.ENTRY_ID.eq(DEBRID_ENTRY.ID))
                .join(DEBRID_CONNECTION)
                .on(DEBRID_CONNECTION.ID.eq(DEBRID_ENTRY.CONNECTION_ID))
                .leftJoin(IDENTIFICATION_OBSERVATION)
                .on(IDENTIFICATION_OBSERVATION.ENTRY_ID.eq(DEBRID_ENTRY.ID))
                .leftJoin(IDENTIFICATION_LEASE)
                .on(IDENTIFICATION_LEASE.ENTRY_ID.eq(DEBRID_ENTRY.ID))
                .where(
                    SERVICE_CONNECTION.USER_ID
                        .eq(userId)
                        .and(match)
                        .and(seekCondition),
                ).orderBy(DEBRID_ENTRY.SIZE_BYTES.desc(), DEBRID_ENTRY.ID.asc())
                .limit(limit + 1)
                .fetch { row ->
                    val status =
                        when {
                            row[ENTRY_IDENTIFICATION.ENTRY_ID] != null -> {
                                IdentificationStatus.IDENTIFIED
                            }

                            row[IDENTIFICATION_OBSERVATION.STATUS] == "IN_PROGRESS" -> {
                                if (row.get("active_identification", Boolean::class.java) == true) {
                                    IdentificationStatus.IN_PROGRESS
                                } else {
                                    IdentificationStatus.INTERRUPTED
                                }
                            }

                            row[IDENTIFICATION_OBSERVATION.STATUS] != null -> {
                                IdentificationStatus.valueOf(requireNotNull(row[IDENTIFICATION_OBSERVATION.STATUS]))
                            }

                            else -> {
                                IdentificationStatus.NOT_ATTEMPTED
                            }
                        }
                    EntrySummary(
                        id = requireNotNull(row[DEBRID_ENTRY.ID]),
                        name = requireNotNull(row[DEBRID_ENTRY.NAME]),
                        sizeBytes = requireNotNull(row[DEBRID_ENTRY.SIZE_BYTES]),
                        videoResolution = row[ENTRY_IDENTIFICATION.VIDEO_RESOLUTION],
                        identificationStatus = status,
                        identificationReason =
                        if (status == IdentificationStatus.INTERRUPTED) {
                            "Identification attempt expired or was superseded"
                        } else {
                            row[IDENTIFICATION_OBSERVATION.REASON]
                        },
                    )
                }
        return CursorPage.fromLimitPlusOne(
            rows = rows,
            limit = limit,
            transform = { it },
            cursorOf = { last -> CursorCodec.encode(MediaCursor.Entry(last.sizeBytes, last.id)) },
        )
    }
}
