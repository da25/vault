package vault.medialibrary.library.query

import org.jooq.DSLContext
import org.jooq.Record
import org.jooq.impl.DSL
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import vault.medialibrary.jooq.tables.references.ENTRY_IDENTIFICATION
import vault.medialibrary.jooq.tables.references.INVENTORY_ENTRY
import vault.medialibrary.jooq.tables.references.LINKED_ACCOUNT
import vault.medialibrary.jooq.tables.references.MEDIA
import vault.medialibrary.jooq.tables.references.MEDIA_EXTERNAL_ID
import vault.medialibrary.jooq.tables.references.WATCH_STATUS
import vault.medialibrary.library.LibraryAvailability
import vault.medialibrary.library.LibraryCopy
import vault.medialibrary.library.LibraryFilter
import vault.medialibrary.library.LibraryMovie
import vault.medialibrary.library.LibraryMovieNotFoundException
import vault.medialibrary.library.LibrarySort
import vault.medialibrary.library.MediaDetail
import vault.medialibrary.library.MediaExternalIds
import vault.medialibrary.library.MediaType
import vault.medialibrary.library.WatchStatus
import vault.medialibrary.library.WatchedFilter
import vault.medialibrary.library.pagination.CursorCodec
import vault.medialibrary.library.pagination.LibraryCursor
import vault.medialibrary.library.pagination.keysetPage
import vault.medialibrary.web.CursorPage
import vault.medialibrary.web.InvalidCursorException
import java.net.URI
import java.time.OffsetDateTime
import java.util.UUID

@Repository
class LibraryQueries(private val dsl: DSLContext) : LibraryAvailability {
    override fun availableMovieIds(userId: UUID, mediaIds: Set<UUID>): Set<UUID> {
        if (mediaIds.isEmpty()) {
            return emptySet()
        }
        return dsl
            .selectDistinct(ENTRY_IDENTIFICATION.MEDIA_ID)
            .from(dsl.visibleCopies(userId))
            .where(ENTRY_IDENTIFICATION.MEDIA_ID.`in`(mediaIds))
            .fetchInto(UUID::class.java)
            .toSet()
    }

    fun get(userId: UUID, movieId: UUID): LibraryMovie =
        movies(userId, LibraryFilter(), null, 1, movieId).items.singleOrNull() ?: throw LibraryMovieNotFoundException()

    // Account validation, the title anchor and the page must observe the same publication.
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    fun list(userId: UUID, filter: LibraryFilter, cursor: String?, limit: Int): CursorPage<LibraryMovie> =
        movies(userId, filter, cursor, limit, null)

    private fun movies(
        userId: UUID,
        filter: LibraryFilter,
        cursor: String?,
        limit: Int,
        movieId: UUID?,
    ): CursorPage<LibraryMovie> {
        val copies = dsl.visibleCopies(userId, filter.connectionIds)
        val newest = DSL.max(INVENTORY_ENTRY.ADDED_AT)
        val latest = newest.`as`("latest")
        val identifiedMovie = ENTRY_IDENTIFICATION.MEDIA_ID
        val recent = filter.sort == LibrarySort.RECENT
        val recentCursor = if (recent) {
            CursorCodec.decode<LibraryCursor.Recent>(cursor)
        } else {
            null
        }
        val grouped = dsl
            .select(identifiedMovie, latest)
            .from(copies)
            .where(movieId?.let(identifiedMovie::eq) ?: DSL.noCondition())
            .groupBy(identifiedMovie)
            .having(
                recentCursor?.let { newest.lt(it.addedAt).or(newest.eq(it.addedAt).and(identifiedMovie.gt(it.id))) }
                    ?: DSL.noCondition(),
            )
        // Every identification references a movie. Only page before joining the catalog
        // when neither the movie nor its watch status can change membership or order.
        val membership = if (recent && filter.search.isEmpty() && filter.watched == WatchedFilter.ALL) {
            grouped.orderBy(latest.desc(), identifiedMovie.asc()).limit(limit + 1)
        } else {
            grouped
        }.asTable("membership")
        val added = requireNotNull(membership.field(latest))
        val title = DSL.lower(MEDIA.TITLE)
        val status = DSL.coalesce(
            DSL
                .select(WATCH_STATUS.STATUS)
                .from(WATCH_STATUS)
                .join(LINKED_ACCOUNT)
                .on(LINKED_ACCOUNT.ID.eq(WATCH_STATUS.ACCOUNT_ID))
                .where(LINKED_ACCOUNT.USER_ID.eq(userId))
                .and(WATCH_STATUS.MEDIA_ID.eq(MEDIA.ID))
                .asField<String>(),
            DSL.inline(WatchStatus.NONE.stored),
        )
        val watched = status.eq(WatchStatus.WATCHED.stored)
        val watchFilter = when (filter.watched) {
            WatchedFilter.ALL -> DSL.noCondition()
            WatchedFilter.WATCHED -> watched
            WatchedFilter.UNWATCHED -> watched.not()
        }
        val query = dsl
            .select(
                MEDIA.ID, MEDIA.TYPE, MEDIA.TITLE, MEDIA.BACKDROP_URL, MEDIA.YOUTUBE_TRAILER_KEY,
                MEDIA.RELEASED_DATE, MEDIA.RUNTIME_MINUTES, MEDIA.GENRES, added, status, MEDIA.LOGO_URL,
            ).from(MEDIA)
            .join(membership)
            .on(MEDIA.ID.eq(requireNotNull(membership.field(ENTRY_IDENTIFICATION.MEDIA_ID))))
            .where(MEDIA.TYPE.eq(filter.type.name))
            .and(
                filter.search.takeIf(String::isNotEmpty)?.let { MEDIA.TITLE.containsIgnoreCase(it) }
                    ?: DSL.noCondition(),
            ).and(watchFilter)
        val rows = when (filter.sort) {
            LibrarySort.TITLE -> {
                val after = CursorCodec.decode<LibraryCursor.Title>(cursor)
                val ordered = query.orderBy(title.asc(), MEDIA.ID.asc())
                val page = if (after != null) {
                    // Use PostgreSQL's ordering key without putting unbounded title text in a URL.
                    val key = dsl
                        .select(title)
                        .from(MEDIA)
                        .where(MEDIA.ID.eq(after.id))
                        .andExists(DSL.selectOne().from(copies).where(ENTRY_IDENTIFICATION.MEDIA_ID.eq(after.id)))
                        .fetchOne(title) ?: throw InvalidCursorException()
                    ordered.seek(key, after.id).limit(limit + 1)
                } else {
                    ordered.limit(limit + 1)
                }
                page.fetch()
            }

            LibrarySort.RECENT -> query.orderBy(added.desc(), MEDIA.ID.asc()).limit(limit + 1).fetch()
        }
        return keysetPage(rows, limit, transform = { row ->
            LibraryMovie(
                id = requireNotNull(row[MEDIA.ID]),
                type = MediaType.valueOf(requireNotNull(row[MEDIA.TYPE])),
                title = requireNotNull(row[MEDIA.TITLE]),
                backdropUrl = row[MEDIA.BACKDROP_URL]?.let(URI::create),
                youtubeTrailerKey = row[MEDIA.YOUTUBE_TRAILER_KEY],
                logoUrl = row[MEDIA.LOGO_URL]?.let(URI::create),
                watchStatus = WatchStatus.entries.single { it.stored == row[status] },
                watched = row[status] == WatchStatus.WATCHED.stored,
                releasedDate = row[MEDIA.RELEASED_DATE],
                runtimeMinutes = row[MEDIA.RUNTIME_MINUTES],
                genres = row[MEDIA.GENRES]?.filterNotNull() ?: emptyList(),
            )
        }, cursorOf = { row ->
            val id = requireNotNull(row[MEDIA.ID])
            when (filter.sort) {
                LibrarySort.TITLE -> LibraryCursor.Title(id)
                LibrarySort.RECENT -> LibraryCursor.Recent(requireNotNull(row[added]), id)
            }
        })
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    fun listCopies(
        userId: UUID,
        movieId: UUID,
        cursor: String?,
        limit: Int,
        connectionIds: Set<UUID> = emptySet(),
    ): CursorPage<LibraryCopy> {
        val after = CursorCodec.decode<LibraryCursor.Copy>(cursor)
        val ordered = orderedCopies(userId, movieId, connectionIds)
        val page = if (after != null) {
            ordered.seek(after.reconnect, after.resolution, after.bytes, after.id).limit(limit + 1)
        } else {
            ordered.limit(limit + 1)
        }
        return keysetPage(page.fetch(), limit, transform = ::copyOf, cursorOf = { row ->
            LibraryCursor.Copy(
                requireNotNull(row[LINKED_ACCOUNT.REAUTHORIZATION_REQUIRED]),
                row[copyRank],
                requireNotNull(row[INVENTORY_ENTRY.SIZE_BYTES]),
                requireNotNull(row[INVENTORY_ENTRY.ID]),
            )
        })
    }

    private val copyRank = DSL
        .choose(ENTRY_IDENTIFICATION.VIDEO_RESOLUTION)
        .`when`("4320p", 8)
        .`when`("2160p", 7)
        .`when`("1440p", 6)
        .`when`("1080p", 5)
        .`when`("720p", 4)
        .`when`("576p", 3)
        .`when`("480p", 2)
        .`when`("SD", 1)
        .otherwise(0)

    private fun orderedCopies(userId: UUID, movieId: UUID, connectionIds: Set<UUID>) = dsl
        .select(
            INVENTORY_ENTRY.ID,
            INVENTORY_ENTRY.ACCOUNT_ID,
            INVENTORY_ENTRY.NAME,
            INVENTORY_ENTRY.SIZE_BYTES,
            ENTRY_IDENTIFICATION.VIDEO_RESOLUTION,
            LINKED_ACCOUNT.REAUTHORIZATION_REQUIRED,
            copyRank,
        ).from(dsl.visibleCopies(userId, connectionIds))
        .where(ENTRY_IDENTIFICATION.MEDIA_ID.eq(movieId))
        .orderBy(
            LINKED_ACCOUNT.REAUTHORIZATION_REQUIRED.asc(),
            copyRank.desc(),
            INVENTORY_ENTRY.SIZE_BYTES.desc(),
            INVENTORY_ENTRY.ID.asc(),
        )

    private fun copyOf(row: Record) = LibraryCopy(
        id = requireNotNull(row[INVENTORY_ENTRY.ID]),
        connectionId = requireNotNull(row[INVENTORY_ENTRY.ACCOUNT_ID]),
        name = requireNotNull(row[INVENTORY_ENTRY.NAME]),
        sizeBytes = requireNotNull(row[INVENTORY_ENTRY.SIZE_BYTES]),
        videoResolution = row[ENTRY_IDENTIFICATION.VIDEO_RESOLUTION],
    )

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    fun detail(userId: UUID, mediaId: UUID): MediaDetail {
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
                .fetchOne() ?: throw LibraryMovieNotFoundException()

        val externalIds = loadExternalIds(mediaId)
        val (watchStatus, watchedAt) = loadWatchStatus(userId, mediaId)
        // The Library page filter does not restrict a movie's own detail page.
        val entries = orderedCopies(userId, mediaId, emptySet()).fetch(::copyOf)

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
                "simkl" -> {
                    simklId = extId?.toLongOrNull()
                    simklSlug = r[MEDIA_EXTERNAL_ID.SLUG]?.trim()?.takeIf { it.matches(Regex("[a-zA-Z0-9_-]+")) }
                }

                "tmdb" -> {
                    tmdbId = extId?.toLongOrNull()
                }

                "imdb" -> {
                    imdbId = extId?.takeIf { it.matches(Regex("[a-zA-Z0-9_-]+")) }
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
        val row = dsl
            .select(WATCH_STATUS.STATUS, WATCH_STATUS.WATCHED_AT)
            .from(WATCH_STATUS)
            .join(LINKED_ACCOUNT)
            .on(LINKED_ACCOUNT.ID.eq(WATCH_STATUS.ACCOUNT_ID))
            .where(LINKED_ACCOUNT.USER_ID.eq(userId))
            .and(WATCH_STATUS.MEDIA_ID.eq(mediaId))
            .fetchOne() ?: return WatchStatus.NONE to null
        return WatchStatus.entries.single { it.stored == row[WATCH_STATUS.STATUS] } to row[WATCH_STATUS.WATCHED_AT]
    }
}
