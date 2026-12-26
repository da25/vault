package vault.medialibrary

import java.time.LocalDate
import java.util.UUID

object MediaMetadataSources {
    const val TMDB = "tmdb"
    const val IMDB = "imdb"
    const val SIMKL = "simkl"
}

data class ExternalIdRef(
    val source: String,
    val externalId: String,
    val slug: String? = null,
)

/**
 * Provider-agnostic upsert payload for a canonical movie in `media`.
 *
 * When [authoritativeCoreFields] is `true` (e.g., TMDB), non-null `title`, `year`, and
 * `youtubeTrailerKey` overwrite existing values while `backdropUrl` only fills NULL gaps.
 * When `false` (e.g., Simkl), `title`, `year`, and `youtubeTrailerKey` only fill NULL gaps
 * (`COALESCE`), while Simkl fanart (`backdropUrl`), `logoUrl`, and rich metadata fields
 * (`releasedDate`, `runtimeMinutes`, `director`, `genres`, `overview`, `originalLanguage`,
 * `country`, `certification`, `posterUrl`) update directly.
 */
data class CanonicalMovieUpsert(
    val source: String,
    val externalIds: List<ExternalIdRef>,
    val title: String? = null,
    val year: Int? = null,
    val releasedDate: LocalDate? = null,
    val runtimeMinutes: Int? = null,
    val director: String? = null,
    val genres: List<String>? = null,
    val overview: String? = null,
    val originalLanguage: String? = null,
    val country: String? = null,
    val certification: String? = null,
    val backdropUrl: String? = null,
    val posterUrl: String? = null,
    val logoUrl: String? = null,
    val youtubeTrailerKey: String? = null,
    val authoritativeCoreFields: Boolean = false,
    val schemaVersion: Int? = null,
)

data class MediaBackfillCandidate(
    val mediaId: UUID,
    val tmdbId: Long,
    val hasLegacyFanartBackdrop: Boolean,
)

/** Single write port for Vault's canonical `media`, `media_external_id`, and `media_metadata_sync` tables. */
interface CanonicalMediaStore {
    fun upsertMovie(upsert: CanonicalMovieUpsert): UUID

    fun findOutdatedExternalIds(source: String, schemaVersion: Int, limit: Int): List<String>

    fun refreshFromTmdb(media: MovieMetadata, schemaVersion: Int): Int

    fun findUnenrichedBySimkl(schemaVersion: Int, limit: Int): List<MediaBackfillCandidate>

    fun markSimklSyncAttempted(mediaId: UUID, schemaVersion: Int, fallbackBackdropUrl: String? = null)
}
