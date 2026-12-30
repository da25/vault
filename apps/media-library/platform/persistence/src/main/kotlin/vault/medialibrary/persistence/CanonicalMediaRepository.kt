package vault.medialibrary.persistence

import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Query
import org.jooq.impl.DSL.coalesce
import org.jooq.impl.DSL.condition
import org.jooq.impl.DSL.currentOffsetDateTime
import org.jooq.impl.DSL.inline
import org.jooq.impl.DSL.or
import org.jooq.impl.DSL.value
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import vault.medialibrary.CanonicalMediaStore
import vault.medialibrary.CanonicalMovieUpsert
import vault.medialibrary.ExternalIdRef
import vault.medialibrary.MediaMetadataSources
import vault.medialibrary.MovieMetadata
import vault.medialibrary.jooq.tables.references.ENTRY_IDENTIFICATION
import vault.medialibrary.jooq.tables.references.MEDIA
import vault.medialibrary.jooq.tables.references.MEDIA_EXTERNAL_ID
import vault.medialibrary.jooq.tables.references.MEDIA_METADATA_SYNC
import vault.medialibrary.jooq.tables.references.WATCH_STATUS
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

private const val INSERT_BATCH_SIZE = 500

private val SOURCE_PRIORITY =
    mapOf(
        MediaMetadataSources.TMDB to 0,
        MediaMetadataSources.SIMKL to 1,
        MediaMetadataSources.IMDB to 2,
    )

/**
 * Single owner of writes to `media`, `media_external_id`, and `media_metadata_sync`.
 * Enforces deterministic cross-source precedence and transactional merge-on-link when two
 * previously separate rows later resolve to the same external ID.
 */
@Repository
class CanonicalMediaRepository(private val dsl: DSLContext) : CanonicalMediaStore {
    @Transactional
    override fun upsertMovie(upsert: CanonicalMovieUpsert): UUID {
        val cleanedIds = cleanExternalIds(upsert.externalIds)
        acquireAdvisoryLocks(listOf(cleanedIds))

        val matchedIds = findMatchingMediaIds(cleanedIds)
        val mediaId =
            when {
                matchedIds.isEmpty() -> insertNewMovie(upsert)

                matchedIds.size == 1 -> {
                    val existingId = matchedIds.first()
                    buildUpdateQuery(existingId, upsert).execute()
                    existingId
                }

                else -> {
                    val primaryId = matchedIds.first()
                    for (duplicateId in matchedIds.drop(1)) {
                        mergeDuplicateMedia(primaryId = primaryId, duplicateId = duplicateId)
                    }
                    buildUpdateQuery(primaryId, upsert).execute()
                    primaryId
                }
            }

        upsertExternalIds(mediaId, cleanedIds)
        upsert.schemaVersion?.let { version ->
            buildMetadataSyncUpsert(mediaId, upsert.source.trim().lowercase(), version).execute()
        }
        return mediaId
    }

    @Transactional
    override fun upsertMovies(upserts: List<CanonicalMovieUpsert>): List<UUID> {
        if (upserts.isEmpty()) {
            return emptyList()
        }
        if (upserts.size == 1) {
            return listOf(upsertMovie(upserts.first()))
        }

        val cleanedLists = upserts.map { cleanExternalIds(it.externalIds) }
        acquireAdvisoryLocks(cleanedLists)
        val existingByKey = findMatchingMediaIdsBatch(cleanedLists)

        val resolvedIds = arrayOfNulls<UUID>(upserts.size)
        val newIndices = mutableListOf<Int>()
        val existingIndices = mutableListOf<Int>()
        val pendingNewKeys = HashSet<Pair<String, String>>()
        val intraBatchFallback = mutableListOf<Int>()

        for (i in upserts.indices) {
            val refs = cleanedLists[i]
            val matched = resolveOrderedMatches(refs, existingByKey)
            when {
                matched.isEmpty() -> {
                    val keys = refs.map { it.source to it.externalId }
                    if (keys.any { it in pendingNewKeys }) {
                        intraBatchFallback.add(i)
                    } else {
                        pendingNewKeys.addAll(keys)
                        newIndices.add(i)
                    }
                }

                matched.size == 1 -> {
                    val primaryId = matched.first()
                    resolvedIds[i] = primaryId
                    existingIndices.add(i)
                    refs.forEach { existingByKey[it.source to it.externalId] = primaryId }
                }

                else -> {
                    val primaryId = matched.first()
                    for (duplicateId in matched.drop(1)) {
                        mergeDuplicateMedia(primaryId = primaryId, duplicateId = duplicateId)
                        rewriteMergedId(existingByKey, resolvedIds, duplicateId, primaryId)
                    }
                    resolvedIds[i] = primaryId
                    existingIndices.add(i)
                    refs.forEach { existingByKey[it.source to it.externalId] = primaryId }
                }
            }
        }

        if (newIndices.isNotEmpty()) {
            val insertedIds = insertNewMoviesBatch(newIndices.map { upserts[it] })
            newIndices.forEachIndexed { offset, idx ->
                resolvedIds[idx] = insertedIds[offset]
            }
        }

        if (existingIndices.isNotEmpty()) {
            val updateQueries =
                existingIndices.map { idx ->
                    buildUpdateQuery(requireNotNull(resolvedIds[idx]), upserts[idx])
                }
            dsl.batch(updateQueries).execute()
        }

        val batchIndices = newIndices + existingIndices
        upsertExternalIdsBatch(batchIndices, resolvedIds, cleanedLists)
        upsertMetadataSyncBatch(batchIndices, resolvedIds, upserts)

        for (idx in intraBatchFallback) {
            resolvedIds[idx] = upsertMovie(upserts[idx])
        }

        return resolvedIds.map { requireNotNull(it) }
    }

    override fun findOutdatedExternalIds(source: String, schemaVersion: Int, limit: Int): List<String> = dsl
        .select(MEDIA_EXTERNAL_ID.EXTERNAL_ID)
        .from(MEDIA_EXTERNAL_ID)
        .join(MEDIA)
        .on(MEDIA.ID.eq(MEDIA_EXTERNAL_ID.MEDIA_ID))
        .leftJoin(MEDIA_METADATA_SYNC)
        .on(
            MEDIA_METADATA_SYNC.MEDIA_ID
                .eq(MEDIA.ID)
                .and(MEDIA_METADATA_SYNC.SOURCE.eq(source)),
        ).where(
            MEDIA.TYPE
                .eq("movie")
                .and(MEDIA_EXTERNAL_ID.SOURCE.eq(source))
                .and(
                    MEDIA_METADATA_SYNC.SCHEMA_VERSION
                        .isNull
                        .or(MEDIA_METADATA_SYNC.SCHEMA_VERSION.lt(schemaVersion)),
                ),
        ).orderBy(MEDIA.ID)
        .limit(limit)
        .fetch(MEDIA_EXTERNAL_ID.EXTERNAL_ID)
        .filterNotNull()

    @Transactional
    override fun refreshFromTmdb(media: MovieMetadata, schemaVersion: Int): Int {
        val existingId =
            dsl
                .select(MEDIA_EXTERNAL_ID.MEDIA_ID)
                .from(MEDIA_EXTERNAL_ID)
                .join(MEDIA)
                .on(MEDIA.ID.eq(MEDIA_EXTERNAL_ID.MEDIA_ID))
                .leftJoin(MEDIA_METADATA_SYNC)
                .on(
                    MEDIA_METADATA_SYNC.MEDIA_ID
                        .eq(MEDIA.ID)
                        .and(MEDIA_METADATA_SYNC.SOURCE.eq(MediaMetadataSources.TMDB)),
                ).where(
                    MEDIA.TYPE
                        .eq("movie")
                        .and(MEDIA_EXTERNAL_ID.SOURCE.eq(MediaMetadataSources.TMDB))
                        .and(MEDIA_EXTERNAL_ID.EXTERNAL_ID.eq(media.tmdbId.toString()))
                        .and(
                            MEDIA_METADATA_SYNC.SCHEMA_VERSION
                                .isNull
                                .or(MEDIA_METADATA_SYNC.SCHEMA_VERSION.lt(schemaVersion)),
                        ),
                ).fetchOne(MEDIA_EXTERNAL_ID.MEDIA_ID)
                ?: return 0

        val externalIds =
            buildList {
                add(ExternalIdRef(MediaMetadataSources.TMDB, media.tmdbId.toString()))
                media.imdbId?.takeIf { it.isNotBlank() }?.let {
                    add(ExternalIdRef(MediaMetadataSources.IMDB, it))
                }
            }
        upsertMovie(
            CanonicalMovieUpsert(
                source = MediaMetadataSources.TMDB,
                externalIds = externalIds,
                title = media.title,
                year = media.year,
                backdropUrl = media.backdropUrl,
                youtubeTrailerKey = media.youtubeTrailerKey,
                authoritativeCoreFields = true,
                schemaVersion = schemaVersion,
            ),
        )
        return 1
    }

    private fun cleanExternalIds(externalIds: List<ExternalIdRef>): List<ExternalIdRef> {
        val cleaned =
            externalIds
                .mapNotNull { ref ->
                    val ext = ref.externalId.trim()
                    if (ext.isEmpty()) {
                        null
                    } else {
                        ExternalIdRef(
                            source = ref.source.trim().lowercase(),
                            externalId = ext,
                            slug = ref.slug?.trim()?.takeIf { it.isNotEmpty() },
                        )
                    }
                }.distinctBy { it.source }
        require(cleaned.isNotEmpty()) { "At least one external ID is required to upsert canonical media" }
        return cleaned
    }

    /** Serializes concurrent first-inserts/merges on external IDs in deterministic sorted order in one round-trip. */
    private fun acquireAdvisoryLocks(cleanedLists: List<List<ExternalIdRef>>) {
        val lockKeys =
            cleanedLists
                .asSequence()
                .flatten()
                .map { "${it.source}:${it.externalId}" }
                .distinct()
                .sorted()
                .toList()
        if (lockKeys.isEmpty()) {
            return
        }
        dsl.execute(
            "SELECT pg_advisory_xact_lock(hashtextextended(k, 0)) FROM unnest(?::text[]) AS k",
            lockKeys.toTypedArray(),
        )
    }

    private fun findMatchingMediaIdsBatch(
        cleanedLists: List<List<ExternalIdRef>>,
    ): MutableMap<Pair<String, String>, UUID> {
        val idsBySource = LinkedHashMap<String, MutableSet<String>>()
        for (refs in cleanedLists) {
            for (ref in refs) {
                idsBySource.computeIfAbsent(ref.source) { LinkedHashSet() }.add(ref.externalId)
            }
        }
        if (idsBySource.isEmpty()) {
            return HashMap()
        }
        val conditions: List<Condition> =
            idsBySource.map { (source, extIds) ->
                MEDIA_EXTERNAL_ID.SOURCE
                    .eq(source)
                    .and(MEDIA_EXTERNAL_ID.EXTERNAL_ID.`in`(extIds))
            }
        val result = HashMap<Pair<String, String>, UUID>()
        dsl
            .select(MEDIA_EXTERNAL_ID.SOURCE, MEDIA_EXTERNAL_ID.EXTERNAL_ID, MEDIA_EXTERNAL_ID.MEDIA_ID)
            .from(MEDIA_EXTERNAL_ID)
            .where(or(conditions))
            .fetch()
            .forEach { record ->
                val src = record[MEDIA_EXTERNAL_ID.SOURCE]
                val ext = record[MEDIA_EXTERNAL_ID.EXTERNAL_ID]
                val id = record[MEDIA_EXTERNAL_ID.MEDIA_ID]
                if (src != null && ext != null && id != null) {
                    result[src to ext] = id
                }
            }
        return result
    }

    private fun resolveOrderedMatches(
        refs: List<ExternalIdRef>,
        existingByKey: Map<Pair<String, String>, UUID>,
    ): List<UUID> {
        val found = LinkedHashSet<UUID>()
        for (ref in refs.sortedBy { SOURCE_PRIORITY[it.source] ?: Int.MAX_VALUE }) {
            existingByKey[ref.source to ref.externalId]?.let { found.add(it) }
        }
        return found.toList()
    }

    private fun rewriteMergedId(
        existingByKey: MutableMap<Pair<String, String>, UUID>,
        resolvedIds: Array<UUID?>,
        duplicateId: UUID,
        primaryId: UUID,
    ) {
        for (entry in existingByKey.entries) {
            if (entry.value == duplicateId) {
                entry.setValue(primaryId)
            }
        }
        for (idx in resolvedIds.indices) {
            if (resolvedIds[idx] == duplicateId) {
                resolvedIds[idx] = primaryId
            }
        }
    }

    private fun insertNewMoviesBatch(upserts: List<CanonicalMovieUpsert>): List<UUID> {
        val inserted = ArrayList<UUID>(upserts.size)
        for (chunk in upserts.chunked(INSERT_BATCH_SIZE)) {
            var step =
                dsl.insertInto(
                    MEDIA,
                    MEDIA.TYPE,
                    MEDIA.TITLE,
                    MEDIA.YEAR,
                    MEDIA.RELEASED_DATE,
                    MEDIA.RUNTIME_MINUTES,
                    MEDIA.DIRECTOR,
                    MEDIA.GENRES,
                    MEDIA.OVERVIEW,
                    MEDIA.ORIGINAL_LANGUAGE,
                    MEDIA.COUNTRY,
                    MEDIA.CERTIFICATION,
                    MEDIA.BACKDROP_URL,
                    MEDIA.POSTER_URL,
                    MEDIA.LOGO_URL,
                    MEDIA.YOUTUBE_TRAILER_KEY,
                )
            for (upsert in chunk) {
                val title = upsert.title?.trim()?.takeIf { it.isNotEmpty() } ?: "Untitled"
                val genresArray: Array<String?> = (upsert.genres ?: emptyList()).toTypedArray()
                step =
                    step.values(
                        "movie",
                        title,
                        upsert.year,
                        upsert.releasedDate,
                        upsert.runtimeMinutes?.takeIf { it > 0 },
                        upsert.director,
                        genresArray,
                        upsert.overview,
                        upsert.originalLanguage,
                        upsert.country,
                        upsert.certification,
                        upsert.backdropUrl,
                        upsert.posterUrl,
                        upsert.logoUrl,
                        upsert.youtubeTrailerKey,
                    )
            }
            val chunkIds = step.returningResult(MEDIA.ID).fetch(MEDIA.ID).map { requireNotNull(it) }
            inserted.addAll(chunkIds)
        }
        return inserted
    }

    private fun findMatchingMediaIds(refs: List<ExternalIdRef>): List<UUID> {
        val ordered = refs.sortedBy { SOURCE_PRIORITY[it.source] ?: Int.MAX_VALUE }
        val found = LinkedHashSet<UUID>()
        for (ref in ordered) {
            val id =
                dsl
                    .select(MEDIA_EXTERNAL_ID.MEDIA_ID)
                    .from(MEDIA_EXTERNAL_ID)
                    .where(
                        MEDIA_EXTERNAL_ID.SOURCE
                            .eq(ref.source)
                            .and(MEDIA_EXTERNAL_ID.EXTERNAL_ID.eq(ref.externalId)),
                    ).fetchOne(MEDIA_EXTERNAL_ID.MEDIA_ID)
            if (id != null) {
                found.add(id)
            }
        }
        return found.toList()
    }

    private fun insertNewMovie(upsert: CanonicalMovieUpsert): UUID {
        val title = upsert.title?.trim()?.takeIf { it.isNotEmpty() } ?: "Untitled"
        val genresArray: Array<String?> = (upsert.genres ?: emptyList()).toTypedArray()
        return requireNotNull(
            dsl
                .insertInto(MEDIA)
                .set(MEDIA.TYPE, "movie")
                .set(MEDIA.TITLE, title)
                .set(MEDIA.YEAR, upsert.year)
                .set(MEDIA.RELEASED_DATE, upsert.releasedDate)
                .set(MEDIA.RUNTIME_MINUTES, upsert.runtimeMinutes?.takeIf { it > 0 })
                .set(MEDIA.DIRECTOR, upsert.director)
                .set(MEDIA.GENRES, genresArray)
                .set(MEDIA.OVERVIEW, upsert.overview)
                .set(MEDIA.ORIGINAL_LANGUAGE, upsert.originalLanguage)
                .set(MEDIA.COUNTRY, upsert.country)
                .set(MEDIA.CERTIFICATION, upsert.certification)
                .set(MEDIA.BACKDROP_URL, upsert.backdropUrl)
                .set(MEDIA.POSTER_URL, upsert.posterUrl)
                .set(MEDIA.LOGO_URL, upsert.logoUrl)
                .set(MEDIA.YOUTUBE_TRAILER_KEY, upsert.youtubeTrailerKey)
                .returningResult(MEDIA.ID)
                .fetchSingle(MEDIA.ID),
        )
    }

    private fun buildUpdateQuery(mediaId: UUID, upsert: CanonicalMovieUpsert): Query {
        val title = upsert.title?.trim()?.takeIf { it.isNotEmpty() }
        val runtimeMinutes = upsert.runtimeMinutes?.takeIf { it > 0 }
        val genresArray: Array<String?>? = upsert.genres?.takeIf { it.isNotEmpty() }?.toTypedArray()

        return if (upsert.authoritativeCoreFields) {
            dsl
                .update(MEDIA)
                .set(MEDIA.TITLE, title?.let { value(it) } ?: MEDIA.TITLE)
                .set(MEDIA.YEAR, upsert.year?.let { value(it) } ?: MEDIA.YEAR)
                .set(MEDIA.RELEASED_DATE, upsert.releasedDate?.let { value(it) } ?: MEDIA.RELEASED_DATE)
                .set(MEDIA.RUNTIME_MINUTES, runtimeMinutes?.let { value(it) } ?: MEDIA.RUNTIME_MINUTES)
                .set(MEDIA.DIRECTOR, upsert.director?.let { value(it) } ?: MEDIA.DIRECTOR)
                .set(MEDIA.GENRES, genresArray?.let { value(it) } ?: MEDIA.GENRES)
                .set(MEDIA.OVERVIEW, upsert.overview?.let { value(it) } ?: MEDIA.OVERVIEW)
                .set(MEDIA.ORIGINAL_LANGUAGE, upsert.originalLanguage?.let { value(it) } ?: MEDIA.ORIGINAL_LANGUAGE)
                .set(MEDIA.COUNTRY, upsert.country?.let { value(it) } ?: MEDIA.COUNTRY)
                .set(MEDIA.CERTIFICATION, upsert.certification?.let { value(it) } ?: MEDIA.CERTIFICATION)
                .set(
                    MEDIA.BACKDROP_URL,
                    upsert.backdropUrl?.let { coalesce(MEDIA.BACKDROP_URL, value(it)) } ?: MEDIA.BACKDROP_URL,
                ).set(MEDIA.POSTER_URL, upsert.posterUrl?.let { value(it) } ?: MEDIA.POSTER_URL)
                .set(MEDIA.LOGO_URL, upsert.logoUrl?.let { value(it) } ?: MEDIA.LOGO_URL)
                .set(
                    MEDIA.YOUTUBE_TRAILER_KEY,
                    upsert.youtubeTrailerKey?.let { value(it) } ?: MEDIA.YOUTUBE_TRAILER_KEY,
                ).where(MEDIA.ID.eq(mediaId))
        } else {
            // Non-authoritative core fields (title, year, trailer) only fill NULL gaps;
            // Simkl fanart (backdropUrl), logoUrl, and rich fields update directly.
            dsl
                .update(MEDIA)
                .set(MEDIA.TITLE, title?.let { coalesce(MEDIA.TITLE, value(it)) } ?: MEDIA.TITLE)
                .set(MEDIA.YEAR, upsert.year?.let { coalesce(MEDIA.YEAR, value(it)) } ?: MEDIA.YEAR)
                .set(MEDIA.RELEASED_DATE, upsert.releasedDate?.let { value(it) } ?: MEDIA.RELEASED_DATE)
                .set(MEDIA.RUNTIME_MINUTES, runtimeMinutes?.let { value(it) } ?: MEDIA.RUNTIME_MINUTES)
                .set(MEDIA.DIRECTOR, upsert.director?.let { value(it) } ?: MEDIA.DIRECTOR)
                .set(MEDIA.GENRES, genresArray?.let { value(it) } ?: MEDIA.GENRES)
                .set(MEDIA.OVERVIEW, upsert.overview?.let { value(it) } ?: MEDIA.OVERVIEW)
                .set(MEDIA.ORIGINAL_LANGUAGE, upsert.originalLanguage?.let { value(it) } ?: MEDIA.ORIGINAL_LANGUAGE)
                .set(MEDIA.COUNTRY, upsert.country?.let { value(it) } ?: MEDIA.COUNTRY)
                .set(MEDIA.CERTIFICATION, upsert.certification?.let { value(it) } ?: MEDIA.CERTIFICATION)
                .set(MEDIA.BACKDROP_URL, upsert.backdropUrl?.let { value(it) } ?: MEDIA.BACKDROP_URL)
                .set(
                    MEDIA.POSTER_URL,
                    upsert.posterUrl?.let { coalesce(MEDIA.POSTER_URL, value(it)) } ?: MEDIA.POSTER_URL,
                ).set(MEDIA.LOGO_URL, upsert.logoUrl?.let { value(it) } ?: MEDIA.LOGO_URL)
                .set(
                    MEDIA.YOUTUBE_TRAILER_KEY,
                    upsert.youtubeTrailerKey?.let { coalesce(MEDIA.YOUTUBE_TRAILER_KEY, value(it)) }
                        ?: MEDIA.YOUTUBE_TRAILER_KEY,
                ).where(MEDIA.ID.eq(mediaId))
        }
    }

    private fun mergeDuplicateMedia(primaryId: UUID, duplicateId: UUID) {
        val dup = dsl.selectFrom(MEDIA).where(MEDIA.ID.eq(duplicateId)).fetchOne() ?: return
        // Coalesce any non-null fields from the duplicate onto the surviving primary row.
        dsl
            .update(MEDIA)
            .set(MEDIA.YEAR, coalesce(MEDIA.YEAR, inline(dup.year)))
            .set(MEDIA.RELEASED_DATE, coalesce(MEDIA.RELEASED_DATE, inline(dup.releasedDate)))
            .set(MEDIA.RUNTIME_MINUTES, coalesce(MEDIA.RUNTIME_MINUTES, inline(dup.runtimeMinutes)))
            .set(MEDIA.DIRECTOR, coalesce(MEDIA.DIRECTOR, inline(dup.director)))
            .set(MEDIA.OVERVIEW, coalesce(MEDIA.OVERVIEW, inline(dup.overview)))
            .set(MEDIA.ORIGINAL_LANGUAGE, coalesce(MEDIA.ORIGINAL_LANGUAGE, inline(dup.originalLanguage)))
            .set(MEDIA.COUNTRY, coalesce(MEDIA.COUNTRY, inline(dup.country)))
            .set(MEDIA.CERTIFICATION, coalesce(MEDIA.CERTIFICATION, inline(dup.certification)))
            .set(MEDIA.BACKDROP_URL, coalesce(MEDIA.BACKDROP_URL, inline(dup.backdropUrl)))
            .set(MEDIA.POSTER_URL, coalesce(MEDIA.POSTER_URL, inline(dup.posterUrl)))
            .set(MEDIA.LOGO_URL, coalesce(MEDIA.LOGO_URL, inline(dup.logoUrl)))
            .set(MEDIA.YOUTUBE_TRAILER_KEY, coalesce(MEDIA.YOUTUBE_TRAILER_KEY, inline(dup.youtubeTrailerKey)))
            .where(MEDIA.ID.eq(primaryId))
            .execute()

        val dupGenres = dup.genres?.takeIf { it.isNotEmpty() }
        if (dupGenres != null) {
            dsl
                .update(MEDIA)
                .set(MEDIA.GENRES, dupGenres)
                .where(MEDIA.ID.eq(primaryId).and(condition("cardinality({0}) = 0", MEDIA.GENRES)))
                .execute()
        }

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

        // Move non-conflicting external IDs and metadata sync rows.
        dsl
            .deleteFrom(MEDIA_EXTERNAL_ID)
            .where(
                MEDIA_EXTERNAL_ID.MEDIA_ID
                    .eq(duplicateId)
                    .and(
                        MEDIA_EXTERNAL_ID.SOURCE.`in`(
                            dsl
                                .select(MEDIA_EXTERNAL_ID.SOURCE)
                                .from(MEDIA_EXTERNAL_ID)
                                .where(MEDIA_EXTERNAL_ID.MEDIA_ID.eq(primaryId)),
                        ),
                    ),
            ).execute()
        dsl
            .update(MEDIA_EXTERNAL_ID)
            .set(MEDIA_EXTERNAL_ID.MEDIA_ID, primaryId)
            .where(MEDIA_EXTERNAL_ID.MEDIA_ID.eq(duplicateId))
            .execute()

        dsl
            .deleteFrom(MEDIA_METADATA_SYNC)
            .where(
                MEDIA_METADATA_SYNC.MEDIA_ID
                    .eq(duplicateId)
                    .and(
                        MEDIA_METADATA_SYNC.SOURCE.`in`(
                            dsl
                                .select(MEDIA_METADATA_SYNC.SOURCE)
                                .from(MEDIA_METADATA_SYNC)
                                .where(MEDIA_METADATA_SYNC.MEDIA_ID.eq(primaryId)),
                        ),
                    ),
            ).execute()
        dsl
            .update(MEDIA_METADATA_SYNC)
            .set(MEDIA_METADATA_SYNC.MEDIA_ID, primaryId)
            .where(MEDIA_METADATA_SYNC.MEDIA_ID.eq(duplicateId))
            .execute()

        dsl.deleteFrom(MEDIA).where(MEDIA.ID.eq(duplicateId)).execute()
    }

    private fun upsertExternalIds(mediaId: UUID, refs: List<ExternalIdRef>) {
        if (refs.isEmpty()) {
            return
        }
        dsl.batch(refs.map { buildExternalIdUpsert(mediaId, it) }).execute()
    }

    private fun upsertExternalIdsBatch(
        indices: List<Int>,
        resolvedIds: Array<UUID?>,
        cleanedLists: List<List<ExternalIdRef>>,
    ) {
        val deduped = LinkedHashMap<Pair<UUID, String>, ExternalIdRef>()
        for (idx in indices) {
            val mediaId = requireNotNull(resolvedIds[idx])
            for (ref in cleanedLists[idx]) {
                val key = mediaId to ref.source
                val prev = deduped[key]
                deduped[key] =
                    if (prev != null && ref.slug == null && prev.slug != null) {
                        ref.copy(slug = prev.slug)
                    } else {
                        ref
                    }
            }
        }
        if (deduped.isNotEmpty()) {
            dsl.batch(deduped.map { (key, ref) -> buildExternalIdUpsert(key.first, ref) }).execute()
        }
    }

    private fun buildExternalIdUpsert(mediaId: UUID, ref: ExternalIdRef): Query = dsl
        .insertInto(MEDIA_EXTERNAL_ID)
        .set(MEDIA_EXTERNAL_ID.MEDIA_ID, mediaId)
        .set(MEDIA_EXTERNAL_ID.SOURCE, ref.source)
        .set(MEDIA_EXTERNAL_ID.EXTERNAL_ID, ref.externalId)
        .set(MEDIA_EXTERNAL_ID.SLUG, ref.slug)
        .onConflict(MEDIA_EXTERNAL_ID.MEDIA_ID, MEDIA_EXTERNAL_ID.SOURCE)
        .doUpdate()
        .set(MEDIA_EXTERNAL_ID.EXTERNAL_ID, ref.externalId)
        .set(
            MEDIA_EXTERNAL_ID.SLUG,
            ref.slug?.let { value(it) } ?: MEDIA_EXTERNAL_ID.SLUG,
        )

    private fun upsertMetadataSyncBatch(
        indices: List<Int>,
        resolvedIds: Array<UUID?>,
        upserts: List<CanonicalMovieUpsert>,
    ) {
        val deduped = LinkedHashMap<Pair<UUID, String>, Int>()
        for (idx in indices) {
            val upsert = upserts[idx]
            val version = upsert.schemaVersion ?: continue
            val mediaId = requireNotNull(resolvedIds[idx])
            deduped[mediaId to upsert.source.trim().lowercase()] = version
        }
        if (deduped.isNotEmpty()) {
            val queries = deduped.map { (key, version) -> buildMetadataSyncUpsert(key.first, key.second, version) }
            dsl.batch(queries).execute()
        }
    }

    private fun buildMetadataSyncUpsert(mediaId: UUID, source: String, schemaVersion: Int): Query {
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        return dsl
            .insertInto(MEDIA_METADATA_SYNC)
            .set(MEDIA_METADATA_SYNC.MEDIA_ID, mediaId)
            .set(MEDIA_METADATA_SYNC.SOURCE, source)
            .set(MEDIA_METADATA_SYNC.SCHEMA_VERSION, schemaVersion)
            .set(MEDIA_METADATA_SYNC.SYNCED_AT, now)
            .onConflict(MEDIA_METADATA_SYNC.MEDIA_ID, MEDIA_METADATA_SYNC.SOURCE)
            .doUpdate()
            .set(MEDIA_METADATA_SYNC.SCHEMA_VERSION, schemaVersion)
            .set(MEDIA_METADATA_SYNC.SYNCED_AT, currentOffsetDateTime())
    }

    override fun findMediaIdByExternalId(source: String, externalId: String): UUID? {
        val cleanedSource = source.trim().lowercase()
        val cleanedId = externalId.trim()
        if (cleanedSource.isEmpty() || cleanedId.isEmpty()) {
            return null
        }
        return dsl
            .select(MEDIA_EXTERNAL_ID.MEDIA_ID)
            .from(MEDIA_EXTERNAL_ID)
            .where(
                MEDIA_EXTERNAL_ID.SOURCE
                    .eq(cleanedSource)
                    .and(MEDIA_EXTERNAL_ID.EXTERNAL_ID.eq(cleanedId)),
            ).fetchOne(MEDIA_EXTERNAL_ID.MEDIA_ID)
    }
}
