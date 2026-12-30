package vault.medialibrary.catalog.persistence

import org.jooq.DSLContext
import org.jooq.JSONB
import org.jooq.impl.DSL
import org.jooq.impl.DSL.excluded
import org.jooq.impl.DSL.value
import tools.jackson.databind.json.JsonMapper
import vault.medialibrary.catalog.MetadataSource
import vault.medialibrary.catalog.MovieContribution
import vault.medialibrary.catalog.identity.ExternalMovieId
import vault.medialibrary.catalog.identity.MovieIdNamespace
import vault.medialibrary.catalog.metadata.MovieMetadata
import vault.medialibrary.catalog.metadata.resolveMetadata
import vault.medialibrary.jooq.tables.references.MEDIA
import vault.medialibrary.jooq.tables.references.MEDIA_EXTERNAL_ID
import vault.medialibrary.jooq.tables.references.MEDIA_METADATA_SYNC
import vault.medialibrary.persistence.databaseTimestamp
import java.time.OffsetDateTime
import java.util.UUID

private data class Snapshot(
    val version: Int,
    val syncedAt: OffsetDateTime?,
    val fields: MovieMetadata,
)

/** Runs with all matching movies locked. Older schema versions cannot overwrite newer snapshots. */
internal class MovieMetadataRepository(
    private val dsl: DSLContext,
    private val mapper: JsonMapper,
) {
    // Status-only deltas often repeat a whole list. Only skip exact, independent list contributions.
    // Detail snapshots still record their own freshness even when the metadata is identical.
    fun unchangedListMovies(locked: Set<UUID>, movies: List<MovieContribution>): Map<MovieContribution, UUID> {
        // A shared identifier would already be rejected by the batch. Require a Simkl ID
        // on every row so another row cannot merge away a cached match via an alias.
        if (locked.isEmpty() || movies.any { movie ->
                movie.source != MetadataSource.SIMKL_LIST ||
                    movie.identifiers.none { it.namespace == MovieIdNamespace.SIMKL }
            }
        ) {
            return emptyMap()
        }
        val ext = MEDIA_EXTERNAL_ID
        val sync = MEDIA_METADATA_SYNC
        val rows = dsl
            .select(ext.MEDIA_ID, ext.SOURCE, ext.EXTERNAL_ID, ext.SLUG, sync.METADATA, sync.SCHEMA_VERSION)
            .from(ext)
            .join(sync)
            .on(sync.MEDIA_ID.eq(ext.MEDIA_ID).and(sync.SOURCE.eq(MetadataSource.SIMKL_LIST.code)))
            .where(ext.MEDIA_ID.eq(DSL.any(value(locked.toTypedArray()))))
            .fetch()
            .associateBy { it[ext.SOURCE] to it[ext.EXTERNAL_ID] }

        return buildMap {
            for (movie in movies) {
                val simkl = movie.identifiers.find { it.namespace == MovieIdNamespace.SIMKL } ?: continue
                val saved = rows[simkl.namespace.code to simkl.value] ?: continue
                val id = requireNotNull(saved[ext.MEDIA_ID])
                if (movie.identifiers.any { rows[it.namespace.code to it.value]?.get(ext.MEDIA_ID) != id }) {
                    continue
                }
                val slug = movie.simklSlug?.trim()?.takeIf(String::isNotEmpty)
                if (slug != null && slug != saved[ext.SLUG]) {
                    continue
                }
                val previous = mapper.readValue(requireNotNull(saved[sync.METADATA]).data(), MovieMetadata::class.java)
                if (saved[sync.SCHEMA_VERSION] == (movie.schemaVersion ?: 0) &&
                    movie.metadata.withFallback(previous) == previous
                ) {
                    put(movie, id)
                }
            }
        }
    }

    fun currentTmdbMovie(id: ExternalMovieId.Tmdb, version: Int): UUID? {
        val ref = MEDIA_EXTERNAL_ID
        val sync = MEDIA_METADATA_SYNC
        val row = dsl
            .select(MEDIA.ID, sync.METADATA)
            .from(MEDIA)
            .join(ref)
            .on(ref.MEDIA_ID.eq(MEDIA.ID))
            .join(sync)
            .on(sync.MEDIA_ID.eq(MEDIA.ID))
            .where(ref.SOURCE.eq(id.namespace.code))
            .and(ref.EXTERNAL_ID.eq(id.value))
            .and(sync.SOURCE.eq(MetadataSource.TMDB.code))
            .and(sync.SCHEMA_VERSION.ge(version))
            .forShare()
            .of(MEDIA)
            .fetchOne() ?: return null
        val fields = mapper.readValue(requireNotNull(row.value2()).data(), MovieMetadata::class.java)
        if (fields.title.isNullOrBlank() || fields.backdropUrl.isNullOrBlank()) {
            return null
        }
        return row.value1()
    }

    fun apply(id: UUID, matches: List<UUID>, movie: MovieContribution) {
        val snapshots = load(matches)
        val source = movie.source.code
        val previous = snapshots[source]
        val version = movie.schemaVersion ?: 0
        if (previous == null || version >= previous.version) {
            val fields = movie.metadata.withFallback(previous?.fields ?: MovieMetadata())
            snapshots[source] = Snapshot(version, null, fields)
        } else if (matches.size == 1) {
            return
        }
        for ((key, snapshot) in snapshots) {
            if (matches.size > 1 || key == source) {
                save(id, key, snapshot)
            }
        }
        val metadata = resolveMetadata(snapshots.mapValues { it.value.fields })
        val genres: Array<String?> = metadata.genres.orEmpty().toTypedArray()
        dsl
            .update(MEDIA)
            .set(MEDIA.TITLE, metadata.title ?: "Untitled")
            .set(MEDIA.YEAR, metadata.year)
            .set(MEDIA.RELEASED_DATE, metadata.releasedDate)
            .set(MEDIA.RUNTIME_MINUTES, metadata.runtimeMinutes)
            .set(MEDIA.DIRECTOR, metadata.director)
            .set(MEDIA.GENRES, genres)
            .set(MEDIA.OVERVIEW, metadata.overview)
            .set(MEDIA.ORIGINAL_LANGUAGE, metadata.originalLanguage)
            .set(MEDIA.COUNTRY, metadata.country)
            .set(MEDIA.CERTIFICATION, metadata.certification)
            .set(MEDIA.BACKDROP_URL, metadata.backdropUrl)
            .set(MEDIA.POSTER_URL, metadata.posterUrl)
            .set(MEDIA.LOGO_URL, metadata.logoUrl)
            .set(MEDIA.YOUTUBE_TRAILER_KEY, metadata.youtubeTrailerKey)
            .where(MEDIA.ID.eq(id))
            .execute()
    }

    private fun load(ids: List<UUID>): MutableMap<String, Snapshot> {
        val snapshots = mutableMapOf<String, Snapshot>()
        if (ids.isEmpty()) {
            return snapshots
        }
        val sync = MEDIA_METADATA_SYNC
        dsl
            .select(sync.SOURCE, sync.SCHEMA_VERSION, sync.SYNCED_AT, sync.METADATA)
            .from(sync)
            .where(sync.MEDIA_ID.`in`(ids))
            .orderBy(sync.SCHEMA_VERSION.desc(), sync.SYNCED_AT.desc(), sync.MEDIA_ID)
            .fetch()
            .forEach { row ->
                val source = requireNotNull(row[sync.SOURCE])
                val fields = mapper.readValue(requireNotNull(row[sync.METADATA]).data(), MovieMetadata::class.java)
                val best = snapshots[source]
                snapshots[source] = best?.copy(fields = best.fields.withFallback(fields))
                    ?: Snapshot(requireNotNull(row[sync.SCHEMA_VERSION]), requireNotNull(row[sync.SYNCED_AT]), fields)
            }
        return snapshots
    }

    private fun save(id: UUID, source: String, snapshot: Snapshot) {
        val sync = MEDIA_METADATA_SYNC
        dsl
            .insertInto(sync)
            .set(sync.MEDIA_ID, id)
            .set(sync.SOURCE, source)
            .set(sync.SCHEMA_VERSION, snapshot.version)
            .set(sync.SYNCED_AT, snapshot.syncedAt?.let { value(it) } ?: databaseTimestamp())
            .set(sync.METADATA, JSONB.jsonb(mapper.writeValueAsString(snapshot.fields)))
            .onConflict(sync.MEDIA_ID, sync.SOURCE)
            .doUpdate()
            .set(sync.SCHEMA_VERSION, excluded(sync.SCHEMA_VERSION))
            .set(sync.SYNCED_AT, excluded(sync.SYNCED_AT))
            .set(sync.METADATA, excluded(sync.METADATA))
            .execute()
    }
}
