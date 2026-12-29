package vault.medialibrary.simkl

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClientException
import vault.medialibrary.CanonicalMovieUpsert
import vault.medialibrary.CatalogEnricher
import vault.medialibrary.CatalogEnrichmentResult
import vault.medialibrary.ExternalIdRef
import vault.medialibrary.MediaMetadataSources
import vault.medialibrary.RecommendedMovie
import vault.medialibrary.RelatedMovies

private val logger = LoggerFactory.getLogger(SimklCatalogEnricher::class.java)
private const val SIMKL_FANART_BASE = "https://simkl.in/fanart"
private const val SIMKL_POSTER_BASE = "https://simkl.in/posters"
private const val SIMKL_LOGO_BASE = "https://simkl.in/logos"
private const val SIMKL_SCHEMA_VERSION = 1

/**
 * Unauthenticated Simkl catalog enricher backed by Cloudflare-cached `/movies/{id}` and `/redirect`.
 * Works for all users regardless of whether they have connected a Simkl OAuth account.
 */
@Component
class SimklCatalogEnricher(
    private val client: SimklClient,
    private val settings: SimklSettings,
) : CatalogEnricher {
    override fun enrichMovieByTmdbId(tmdbId: Long): CatalogEnrichmentResult {
        if (settings.clientId.isBlank()) {
            return CatalogEnrichmentResult.Unavailable
        }
        val detail =
            fetchSafely("tmdb:$tmdbId") {
                val simklId = client.resolveSimklIdByTmdb(tmdbId) ?: return CatalogEnrichmentResult.NotFound
                client.fetchMovieDetail(simklId) ?: return CatalogEnrichmentResult.NotFound
            } ?: return CatalogEnrichmentResult.Unavailable
        if (detail.tmdbId != null && detail.tmdbId != tmdbId) {
            logger
                .atWarn()
                .addKeyValue("requestedTmdbId", tmdbId)
                .addKeyValue("simklId", detail.simklId)
                .addKeyValue("returnedTmdbId", detail.tmdbId)
                .log("Simkl /redirect resolved a movie with a mismatched TMDB ID; skipping enrichment")
            return CatalogEnrichmentResult.NotFound
        }
        return CatalogEnrichmentResult.Enriched(toUpsert(detail, overrideTmdbId = tmdbId))
    }

    override fun enrichMovieBySimklId(simklId: Long): CatalogEnrichmentResult {
        if (settings.clientId.isBlank()) {
            return CatalogEnrichmentResult.Unavailable
        }
        val detail =
            fetchSafely("simkl:$simklId") {
                client.fetchMovieDetail(simklId) ?: return CatalogEnrichmentResult.NotFound
            } ?: return CatalogEnrichmentResult.Unavailable
        return CatalogEnrichmentResult.Enriched(toUpsert(detail))
    }

    override fun enrichMovieByImdbId(imdbId: String): CatalogEnrichmentResult {
        if (settings.clientId.isBlank()) {
            return CatalogEnrichmentResult.Unavailable
        }
        val detail =
            fetchSafely("imdb:$imdbId") {
                val simklId = client.resolveSimklIdByImdb(imdbId) ?: return CatalogEnrichmentResult.NotFound
                client.fetchMovieDetail(simklId) ?: return CatalogEnrichmentResult.NotFound
            } ?: return CatalogEnrichmentResult.Unavailable
        return CatalogEnrichmentResult.Enriched(toUpsert(detail, overrideImdbId = imdbId))
    }

    override fun movieRelated(simklId: Long, limit: Int): RelatedMovies {
        if (settings.clientId.isBlank() || simklId <= 0L || limit <= 0) {
            return RelatedMovies()
        }
        val detail =
            fetchSafely("simkl-related:$simklId") { client.fetchMovieDetail(simklId) } ?: return RelatedMovies()
        return RelatedMovies(
            recommendations = detail.recommendations.take(limit).map(::toRecommendedMovie),
            similar = detail.similar.take(limit).map(::toRecommendedMovie),
        )
    }

    private fun toRecommendedMovie(rec: SimklRecommendedMovie): RecommendedMovie = RecommendedMovie(
        simklId = rec.simklId,
        slug = rec.slug,
        title = rec.title,
        year = rec.year,
        backdropUrl = rec.fanartPath?.let { "$SIMKL_FANART_BASE/${it}_mobile.webp" },
        logoUrl = rec.logoPath?.let { "$SIMKL_LOGO_BASE/${it}_w.avif" },
    )

    private inline fun fetchSafely(lookupKey: String, block: () -> SimklMovieDetail?): SimklMovieDetail? = try {
        block()
    } catch (ex: RestClientException) {
        logger
            .atWarn()
            .addKeyValue("lookupKey", lookupKey)
            .addKeyValue("failureType", ex::class.simpleName)
            .log("Simkl public catalog enrichment unavailable")
        null
    } catch (ex: SimklRateLimitException) {
        logger
            .atWarn()
            .addKeyValue("lookupKey", lookupKey)
            .addKeyValue("retryAfterSeconds", ex.retryAfterSeconds)
            .log("Simkl public catalog enrichment rate-limited")
        null
    }

    private fun toUpsert(
        detail: SimklMovieDetail,
        overrideTmdbId: Long? = null,
        overrideImdbId: String? = null,
    ): CanonicalMovieUpsert {
        val resolvedTmdbId = overrideTmdbId ?: detail.tmdbId
        val resolvedImdbId = overrideImdbId ?: detail.imdbId
        val externalIds =
            buildList {
                add(ExternalIdRef(MediaMetadataSources.SIMKL, detail.simklId.toString(), detail.slug))
                resolvedTmdbId?.let { add(ExternalIdRef(MediaMetadataSources.TMDB, it.toString())) }
                resolvedImdbId?.takeIf { it.isNotBlank() }?.let { add(ExternalIdRef(MediaMetadataSources.IMDB, it)) }
            }
        return CanonicalMovieUpsert(
            source = MediaMetadataSources.SIMKL,
            externalIds = externalIds,
            title = detail.title,
            year = detail.year,
            releasedDate = detail.releasedDate,
            runtimeMinutes = detail.runtimeMinutes,
            director = detail.director,
            genres = detail.genres,
            overview = detail.overview,
            originalLanguage = detail.originalLanguage,
            country = detail.country,
            certification = detail.certification,
            backdropUrl = detail.fanartPath?.takeIf { it.isNotBlank() }?.let { "$SIMKL_FANART_BASE/${it}_mobile.webp" },
            posterUrl = detail.posterPath?.takeIf { it.isNotBlank() }?.let { "$SIMKL_POSTER_BASE/${it}_w.webp" },
            logoUrl = detail.logoPath?.takeIf { it.isNotBlank() }?.let { "$SIMKL_LOGO_BASE/${it}_w.avif" },
            youtubeTrailerKey = detail.youtubeTrailerKey,
            authoritativeCoreFields = false,
            schemaVersion = SIMKL_SCHEMA_VERSION,
        )
    }
}
