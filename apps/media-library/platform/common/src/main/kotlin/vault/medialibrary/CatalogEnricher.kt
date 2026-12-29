package vault.medialibrary

data class RecommendedMovie(
    val simklId: Long,
    val slug: String?,
    val title: String,
    val year: Int?,
    val backdropUrl: String?,
    val logoUrl: String?,
)

data class CastMember(
    val id: Long,
    val name: String,
    val character: String?,
    val profileUrl: String?,
)

data class RelatedMovies(
    val recommendations: List<RecommendedMovie> = emptyList(),
    val similar: List<RecommendedMovie> = emptyList(),
)

sealed interface CatalogEnrichmentResult {
    data class Enriched(val upsert: CanonicalMovieUpsert) : CatalogEnrichmentResult

    data object NotFound : CatalogEnrichmentResult

    data object Unavailable : CatalogEnrichmentResult
}

/**
 * Public, unauthenticated movie catalog enrichment port (requires no user OAuth account).
 * Used during identification, deep-link resolution, and Movie Details page enrichment.
 */
interface CatalogEnricher {
    /** Fetches a canonical movie enrichment payload by TMDB ID, distinguishing not-found from transient unavailability. */
    fun enrichMovieByTmdbId(tmdbId: Long): CatalogEnrichmentResult

    /** Fetches a canonical movie enrichment payload directly by Simkl ID (Cloudflare-cached, zero /redirect calls). */
    fun enrichMovieBySimklId(simklId: Long): CatalogEnrichmentResult = CatalogEnrichmentResult.Unavailable

    /** Fetches a canonical movie enrichment payload by IMDb ID. */
    fun enrichMovieByImdbId(imdbId: String): CatalogEnrichmentResult = CatalogEnrichmentResult.Unavailable

    /** Returns viewer-recommended and thematically similar movies from Cloudflare-cached catalog metadata. */
    fun movieRelated(simklId: Long, limit: Int = 12): RelatedMovies = RelatedMovies()
}
