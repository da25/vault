package vault.medialibrary.watchlist.query

import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.impl.DSL
import org.springframework.stereotype.Repository
import vault.medialibrary.catalog.MetadataSource
import vault.medialibrary.catalog.identity.MovieIdNamespace
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.jooq.tables.references.LINKED_ACCOUNT
import vault.medialibrary.jooq.tables.references.MEDIA
import vault.medialibrary.jooq.tables.references.MEDIA_EXTERNAL_ID
import vault.medialibrary.jooq.tables.references.MEDIA_METADATA_SYNC
import vault.medialibrary.jooq.tables.references.WATCH_STATUS
import vault.medialibrary.library.WatchStatus
import vault.medialibrary.watchlist.WatchlistProperties
import vault.medialibrary.watchlist.WatchlistSort
import vault.medialibrary.watchlist.simkl.SIMKL_METADATA_SCHEMA_VERSION
import vault.medialibrary.web.CursorPage
import vault.medialibrary.web.InvalidCursorException
import java.nio.charset.CharacterCodingException
import java.time.Clock
import java.time.DateTimeException
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.Base64
import java.util.UUID

data class WatchlistRow(
    val mediaId: UUID,
    val simklId: Long,
    val simklSlug: String?,
    val imdbId: String?,
    val title: String,
    val year: Int?,
    val backdropUrl: String?,
    val posterUrl: String?,
    val logoUrl: String?,
    val youtubeTrailerKey: String?,
    val runtimeMinutes: Int?,
    val genres: List<String>,
    val needsDetails: Boolean,
)

@Repository
class WatchlistQueries(
    private val dsl: DSLContext,
    private val clock: Clock,
    settings: WatchlistProperties,
) {
    private val freshness = settings.metadata

    fun missingMovieDetails(userId: UUID, ids: Set<UUID>): List<Long> = dsl
        .select(MEDIA_EXTERNAL_ID.EXTERNAL_ID)
        .from(WATCH_STATUS)
        .join(MEDIA)
        .on(MEDIA.ID.eq(WATCH_STATUS.MEDIA_ID))
        .join(LINKED_ACCOUNT)
        .on(LINKED_ACCOUNT.ID.eq(WATCH_STATUS.ACCOUNT_ID))
        .join(MEDIA_EXTERNAL_ID)
        .on(MEDIA_EXTERNAL_ID.MEDIA_ID.eq(WATCH_STATUS.MEDIA_ID))
        .leftJoin(MEDIA_METADATA_SYNC)
        .on(
            MEDIA_METADATA_SYNC.MEDIA_ID
                .eq(WATCH_STATUS.MEDIA_ID)
                .and(MEDIA_METADATA_SYNC.SOURCE.eq(MetadataSource.SIMKL.code)),
        ).where(LINKED_ACCOUNT.USER_ID.eq(userId))
        .and(LINKED_ACCOUNT.PROVIDER.eq(ServiceProvider.simkl))
        .and(WATCH_STATUS.STATUS.eq(WatchStatus.PLAN_TO_WATCH.stored))
        .and(MEDIA_EXTERNAL_ID.SOURCE.eq(MovieIdNamespace.SIMKL.code))
        .and(LINKED_ACCOUNT.REAUTHORIZATION_REQUIRED.isFalse)
        .and(MEDIA.ID.`in`(ids))
        .and(needsDetails())
        .fetch { requireNotNull(it.value1()).toLong() }

    fun plannedMovies(
        accountId: UUID,
        sort: WatchlistSort,
        search: String,
        cursor: String?,
        limit: Int,
    ): CursorPage<WatchlistRow> {
        val release = MEDIA.RELEASED_DATE
        val scope = UUID.nameUUIDFromBytes("$accountId|$sort|${search.trim()}".toByteArray())
        val position = cursor?.let { WatchlistCursor.decode(scope, it, sort) }
        // Keep upcoming titles in the same bucket if the next page is fetched after midnight.
        val today = position?.asOf ?: LocalDate.now(clock)
        val condition = WATCH_STATUS.ACCOUNT_ID
            .eq(accountId)
            .and(WATCH_STATUS.STATUS.eq(WatchStatus.PLAN_TO_WATCH.stored))
            .and(
                if (search.isBlank()) {
                    DSL.noCondition()
                } else {
                    MEDIA.TITLE.containsIgnoreCase(search.trim())
                },
            )
        val group = DSL.`when`(release.le(today), 0).`when`(release.isNotNull, 1).otherwise(2)
        // A fixed origin keeps the key stable between page requests on different days.
        val day = DSL.localDateDiff(release, DSL.value(LocalDate.EPOCH))
        val releaseKey = DSL
            .`when`(release.le(today), day.neg())
            .`when`(release.isNotNull, day)
            .otherwise(DSL.coalesce(MEDIA.YEAR, 0).neg())
        val added = DSL.coalesce(WATCH_STATUS.ADDED_AT, OffsetDateTime.parse("1970-01-01T00:00:00Z"))
        return when (sort) {
            WatchlistSort.RELEASED -> page(
                condition,
                scope,
                position,
                today,
                limit,
                group,
                releaseKey,
                String::toInt,
            )

            WatchlistSort.RECENT -> page(
                condition,
                scope,
                position,
                today,
                limit,
                DSL.`when`(WATCH_STATUS.ADDED_AT.isNull, 1).otherwise(0),
                added,
                OffsetDateTime::parse,
                recent = true,
            )

            WatchlistSort.TITLE -> page(
                condition,
                scope,
                position,
                today,
                limit,
                DSL.inline(0),
                DSL.lower(MEDIA.TITLE),
                { it },
            )
        }
    }

    private fun needsDetails(): Condition {
        val today = LocalDate.now(clock)
        val now = OffsetDateTime.now(clock)
        val cutoff = DSL
            .`when`(MEDIA.RELEASED_DATE.isNull, now.minus(freshness.undated))
            .`when`(MEDIA.RELEASED_DATE.ge(today.minusDays(30)), now.minus(freshness.recent))
            .otherwise(now.minus(freshness.older))
        return DSL
            .coalesce(MEDIA_METADATA_SYNC.SCHEMA_VERSION, 0)
            .lt(SIMKL_METADATA_SCHEMA_VERSION)
            .or(MEDIA_METADATA_SYNC.SYNCED_AT.lt(cutoff))
    }

    private fun <T> page(
        condition: Condition,
        scope: UUID,
        position: WatchlistCursor?,
        today: LocalDate,
        limit: Int,
        bucket: Field<Int>,
        key: Field<T>,
        parse: (String) -> T,
        recent: Boolean = false,
    ): CursorPage<WatchlistRow> {
        val after = if (position == null) {
            DSL.noCondition()
        } else {
            val value = runCatching { parse(position.key) }.getOrElse { throw InvalidCursorException() }
            val beyond = if (recent) {
                key.lt(value)
            } else {
                key.gt(value)
            }
            bucket.gt(position.bucket).or(
                bucket.eq(position.bucket).and(
                    beyond.or(key.eq(value).and(MEDIA.ID.gt(position.id))),
                ),
            )
        }
        val rank = bucket.`as`("sort_bucket")
        val sortKey = key.`as`("sort_key")
        // The cursor encodes null dates as a separate bucket. Native null ordering is equivalent
        // and lets PostgreSQL use watch_status_account_status_added_idx for the recent page.
        val ordering = if (recent) {
            listOf(WATCH_STATUS.ADDED_AT.desc().nullsLast(), WATCH_STATUS.MEDIA_ID.asc())
        } else {
            listOf(rank.asc(), sortKey.asc(), MEDIA.ID.asc())
        }
        val details = DSL.field(needsDetails()).`as`("needs_details")
        val simklExt = MEDIA_EXTERNAL_ID.`as`("simkl_ext")
        val imdbExt = MEDIA_EXTERNAL_ID.`as`("imdb_ext")
        val fetched =
            dsl
                .select(
                    MEDIA.ID,
                    simklExt.EXTERNAL_ID,
                    simklExt.SLUG,
                    imdbExt.EXTERNAL_ID,
                    rank,
                    sortKey,
                    details,
                    MEDIA.TITLE,
                    MEDIA.YEAR,
                    MEDIA.BACKDROP_URL,
                    MEDIA.POSTER_URL,
                    MEDIA.LOGO_URL,
                    MEDIA.YOUTUBE_TRAILER_KEY,
                    MEDIA.RUNTIME_MINUTES,
                    MEDIA.GENRES,
                ).from(WATCH_STATUS)
                .join(MEDIA)
                .on(MEDIA.ID.eq(WATCH_STATUS.MEDIA_ID))
                .join(simklExt)
                .on(simklExt.MEDIA_ID.eq(MEDIA.ID).and(simklExt.SOURCE.eq(MovieIdNamespace.SIMKL.code)))
                .leftJoin(imdbExt)
                .on(imdbExt.MEDIA_ID.eq(MEDIA.ID).and(imdbExt.SOURCE.eq(MovieIdNamespace.IMDB.code)))
                .leftJoin(MEDIA_METADATA_SYNC)
                .on(
                    MEDIA_METADATA_SYNC.MEDIA_ID
                        .eq(
                            MEDIA.ID,
                        ).and(MEDIA_METADATA_SYNC.SOURCE.eq(MetadataSource.SIMKL.code)),
                ).where(condition.and(after))
                .orderBy(ordering)
                .limit(limit + 1)
                .fetch()

        val slice = fetched.take(limit)
        val cursor = if (fetched.size > limit) {
            val last = slice.last()
            WatchlistCursor(
                today,
                requireNotNull(last[rank]),
                requireNotNull(last[MEDIA.ID]),
                requireNotNull(last[sortKey]).toString(),
            ).encode(scope)
        } else {
            null
        }
        val rows =
            slice.map { record ->
                val simklId = requireNotNull(record[simklExt.EXTERNAL_ID]).toLong()
                WatchlistRow(
                    mediaId = requireNotNull(record[MEDIA.ID]),
                    simklId = simklId,
                    simklSlug = record[simklExt.SLUG],
                    imdbId = record[imdbExt.EXTERNAL_ID],
                    title = requireNotNull(record[MEDIA.TITLE]),
                    year = record[MEDIA.YEAR],
                    backdropUrl = record[MEDIA.BACKDROP_URL],
                    posterUrl = record[MEDIA.POSTER_URL],
                    logoUrl = record[MEDIA.LOGO_URL],
                    youtubeTrailerKey = record[MEDIA.YOUTUBE_TRAILER_KEY],
                    runtimeMinutes = record[MEDIA.RUNTIME_MINUTES],
                    genres = record[MEDIA.GENRES]?.filterNotNull() ?: emptyList(),
                    needsDetails = record[details] == true,
                )
            }
        return CursorPage(rows, cursor)
    }
}

private data class WatchlistCursor(
    val asOf: LocalDate,
    val bucket: Int,
    val id: UUID,
    val key: String,
) {
    fun encode(scope: UUID): String = Base64
        .getUrlEncoder()
        .withoutPadding()
        .encodeToString("$scope|$asOf|$bucket|$id|$key".toByteArray())

    companion object {
        fun decode(scope: UUID, raw: String, sort: WatchlistSort): WatchlistCursor = try {
            val parts = Base64
                .getUrlDecoder()
                .decode(raw)
                .decodeToString(throwOnInvalidSequence = true)
                .split('|', limit = 5)
            require(parts.size == 5 && parts.first() == scope.toString())
            val bucket = parts[2].toInt()
            val lastBucket = when (sort) {
                WatchlistSort.RELEASED -> 2
                WatchlistSort.RECENT -> 1
                WatchlistSort.TITLE -> 0
            }
            require(bucket in 0..lastBucket)
            val date = LocalDate.parse(parts[1])
            require(date.year in 1..9999)
            WatchlistCursor(date, bucket, UUID.fromString(parts[3]), parts[4])
        } catch (_: DateTimeException) {
            throw InvalidCursorException()
        } catch (_: CharacterCodingException) {
            throw InvalidCursorException()
        } catch (_: IllegalArgumentException) {
            throw InvalidCursorException()
        }
    }
}
