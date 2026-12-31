package vault.medialibrary.catalog.persistence

import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.jooq.impl.DSL.excluded
import org.jooq.impl.DSL.row
import org.springframework.dao.TransientDataAccessResourceException
import vault.medialibrary.catalog.identity.ExternalMovieId
import vault.medialibrary.catalog.identity.MovieIdNamespace
import vault.medialibrary.catalog.identity.MovieIdentityConflictException
import vault.medialibrary.catalog.identity.MovieWatchConflictException
import vault.medialibrary.jooq.tables.references.ENTRY_IDENTIFICATION
import vault.medialibrary.jooq.tables.references.MEDIA
import vault.medialibrary.jooq.tables.references.MEDIA_EXTERNAL_ID
import vault.medialibrary.jooq.tables.references.WATCH_STATUS
import java.util.UUID

// Survivor selection is independent of which source supplied a movie's metadata.
private val MATCH_PRIORITY = listOf(MovieIdNamespace.TMDB, MovieIdNamespace.SIMKL, MovieIdNamespace.IMDB)
    .map { it.code }

internal class MovieIdentityRepository(private val dsl: DSLContext) {
    /** Acquire the entire batch's identifier locks before taking movie locks, regardless of input order. */
    fun lock(refs: Collection<ExternalMovieId>): Set<UUID> {
        if (refs.isEmpty()) {
            return emptySet()
        }
        val keys = refs.map { "${it.namespace.code}:${it.value}" }.distinct()
        dsl.execute(
            "SELECT pg_advisory_xact_lock(hashtextextended(k, 0)) FROM unnest(?::text[]) AS keys(k) ORDER BY k COLLATE \"C\"",
            keys.toTypedArray(),
        )
        val ids = refs.chunked(1000).flatMap(::matches).toSet()
        if (ids.isEmpty()) {
            return emptySet()
        }
        val locked = dsl
            .select(MEDIA.ID)
            .from(MEDIA)
            .where(MEDIA.ID.eq(DSL.any(DSL.value(ids.toTypedArray()))))
            .orderBy(MEDIA.ID)
            .forUpdate()
            .fetch()
        if (locked.size != ids.size) {
            throw TransientDataAccessResourceException("Movie identity changed during reconciliation")
        }
        return ids
    }

    private fun matches(refs: Collection<ExternalMovieId>): List<UUID> {
        val ext = MEDIA_EXTERNAL_ID
        return dsl
            .select(ext.SOURCE, ext.MEDIA_ID)
            .from(ext)
            .where(row(ext.SOURCE, ext.EXTERNAL_ID).`in`(refs.map { row(it.namespace.code, it.value) }))
            .fetch()
            .sortedBy { MATCH_PRIORITY.indexOf(it.value1()) }
            .map { requireNotNull(it.value2()) }
            .distinct()
    }

    fun resolve(refs: List<ExternalMovieId>): List<UUID> {
        val ids = matches(refs)
        if (ids.isEmpty()) {
            return ids
        }
        val expected = refs.associate { it.namespace.code to it.value }.toMutableMap()
        val ext = MEDIA_EXTERNAL_ID
        dsl
            .select(ext.SOURCE, ext.EXTERNAL_ID)
            .from(ext)
            .where(ext.MEDIA_ID.`in`(ids))
            .fetch()
            .forEach {
                val namespace = requireNotNull(it.value1())
                val id = requireNotNull(it.value2())
                val previous = expected.put(namespace, id)
                if (previous != null && previous != id) {
                    throw MovieIdentityConflictException(namespace)
                }
            }
        if (ids.size > 1) {
            checkWatchHistory(ids)
        }
        return ids
    }

    private fun checkWatchHistory(ids: List<UUID>) {
        val status = WATCH_STATUS
        val rows = dsl
            .select(status.ACCOUNT_ID, status.STATUS, status.ADDED_AT, status.WATCHED_AT)
            .from(status)
            .where(status.MEDIA_ID.`in`(ids))
            .orderBy(status.ACCOUNT_ID, status.MEDIA_ID)
            .forUpdate()
            .fetch()
        // A watch date and a date added are not revisions. Never rank these as last-write timestamps.
        if (rows.groupBy { it.value1() }.values.any { history -> history.any { it != history.first() } }) {
            throw MovieWatchConflictException()
        }
    }

    fun create(): UUID = requireNotNull(
        dsl
            .insertInto(MEDIA)
            .set(MEDIA.TYPE, "movie")
            .set(MEDIA.TITLE, "Untitled")
            .returningResult(MEDIA.ID)
            .fetchSingle(MEDIA.ID),
    )

    fun merge(primaryId: UUID, duplicateId: UUID) {
        // Re-point entry_identification rows.
        dsl
            .update(ENTRY_IDENTIFICATION)
            .set(ENTRY_IDENTIFICATION.MEDIA_ID, primaryId)
            .where(ENTRY_IDENTIFICATION.MEDIA_ID.eq(duplicateId))
            .execute()

        // Re-point watch_status rows (drop duplicate if the same account already tracks primaryId).
        dsl
            .deleteFrom(WATCH_STATUS)
            .where(
                WATCH_STATUS.MEDIA_ID
                    .eq(duplicateId)
                    .and(
                        WATCH_STATUS.ACCOUNT_ID.`in`(
                            dsl
                                .select(WATCH_STATUS.ACCOUNT_ID)
                                .from(WATCH_STATUS)
                                .where(WATCH_STATUS.MEDIA_ID.eq(primaryId)),
                        ),
                    ),
            ).execute()
        dsl
            .update(WATCH_STATUS)
            .set(WATCH_STATUS.MEDIA_ID, primaryId)
            .where(WATCH_STATUS.MEDIA_ID.eq(duplicateId))
            .execute()

        // Conflicting namespaces were rejected before writes. Unique IDs can move intact.
        dsl
            .update(MEDIA_EXTERNAL_ID)
            .set(MEDIA_EXTERNAL_ID.MEDIA_ID, primaryId)
            .where(MEDIA_EXTERNAL_ID.MEDIA_ID.eq(duplicateId))
            .execute()
        dsl.deleteFrom(MEDIA).where(MEDIA.ID.eq(duplicateId)).execute()
    }

    fun attach(mediaId: UUID, refs: List<ExternalMovieId>, simklSlug: String?) {
        val ext = MEDIA_EXTERNAL_ID
        val slug = simklSlug?.trim()?.takeIf(String::isNotEmpty)
        val rows = refs.map { ref ->
            val urlSlug = slug?.takeIf { ref.namespace == MovieIdNamespace.SIMKL }
            row(mediaId, ref.namespace.code, ref.value, urlSlug)
        }
        // resolve already checked the identifiers. A missing slug must never clear a known one.
        dsl
            .insertInto(ext, ext.MEDIA_ID, ext.SOURCE, ext.EXTERNAL_ID, ext.SLUG)
            .valuesOfRows(rows)
            .onConflict(ext.MEDIA_ID, ext.SOURCE)
            .doUpdate()
            .set(ext.SLUG, excluded(ext.SLUG))
            .where(excluded(ext.SLUG).isNotNull.and(ext.SLUG.isDistinctFrom(excluded(ext.SLUG))))
            .execute()
    }
}
