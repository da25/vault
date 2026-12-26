package vault.medialibrary

sealed interface CatalogEnrichmentResult {
    data class Enriched(val upsert: CanonicalMovieUpsert) : CatalogEnrichmentResult

    data object NotFound : CatalogEnrichmentResult

    data object Unavailable : CatalogEnrichmentResult
}

/**
 * Public, unauthenticated movie catalog enrichment port (requires no user OAuth account).
 * Used during identification and one-time backfill to enrich canonical `media` rows with
 * Simkl fanart, logos, release dates, runtime, genres, director, and overview.
 */
interface CatalogEnricher {
    /** Fetches a canonical movie enrichment payload by TMDB ID, distinguishing not-found from transient unavailability. */
    fun enrichMovieByTmdbId(tmdbId: Long): CatalogEnrichmentResult
}
