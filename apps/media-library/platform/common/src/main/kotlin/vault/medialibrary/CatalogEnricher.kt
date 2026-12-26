package vault.medialibrary

/**
 * Public, unauthenticated movie catalog enrichment port (requires no user OAuth account).
 * Used during identification and one-time backfill to enrich canonical `media` rows with
 * Simkl fanart, logos, release dates, runtime, genres, director, and overview.
 */
interface CatalogEnricher {
    /** Fetches a canonical movie enrichment payload by TMDB ID, or `null` if unavailable or not found. */
    fun enrichMovieByTmdbId(tmdbId: Long): CanonicalMovieUpsert?
}
