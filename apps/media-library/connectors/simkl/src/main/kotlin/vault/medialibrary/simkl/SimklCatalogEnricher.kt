package vault.medialibrary.simkl

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClientException
import vault.medialibrary.CanonicalMovieUpsert
import vault.medialibrary.CatalogEnricher
import vault.medialibrary.CatalogEnrichmentResult
import vault.medialibrary.ExternalIdRef
import vault.medialibrary.MediaMetadataSources

private val logger = LoggerFactory.getLogger(SimklCatalogEnricher::class.java)
private const val SIMKL_FANART_BASE = "https://simkl.in/fanart"
private const val SIMKL_POSTER_BASE = "https://simkl.in/posters"
private const val SIMKL_LOGO_BASE = "https://simkl.in/logos"
private const val SIMKL_SCHEMA_VERSION = 1

/**
 * Unauthenticated Simkl catalog enricher backed by Cloudflare-cached `/redirect` + `/movies/{id}`.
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
            try {
                val simklId = client.resolveSimklIdByTmdb(tmdbId) ?: return CatalogEnrichmentResult.NotFound
                client.fetchMovieDetail(simklId) ?: return CatalogEnrichmentResult.NotFound
            } catch (ex: RestClientException) {
                logger
                    .atWarn()
                    .addKeyValue("tmdbId", tmdbId)
                    .addKeyValue("failureType", ex::class.simpleName)
                    .log("Simkl public catalog enrichment unavailable; falling back to TMDB metadata")
                return CatalogEnrichmentResult.Unavailable
            } catch (ex: SimklRateLimitException) {
                logger
                    .atWarn()
                    .addKeyValue("tmdbId", tmdbId)
                    .addKeyValue("retryAfterSeconds", ex.retryAfterSeconds)
                    .log("Simkl public catalog enrichment rate-limited; falling back to TMDB metadata")
                return CatalogEnrichmentResult.Unavailable
            }
        if (detail.tmdbId != null && detail.tmdbId != tmdbId) {
            logger
                .atWarn()
                .addKeyValue("requestedTmdbId", tmdbId)
                .addKeyValue("simklId", detail.simklId)
                .addKeyValue("returnedTmdbId", detail.tmdbId)
                .log("Simkl /redirect resolved a movie with a mismatched TMDB ID; skipping enrichment")
            return CatalogEnrichmentResult.NotFound
        }
        val externalIds =
            buildList {
                add(ExternalIdRef(MediaMetadataSources.SIMKL, detail.simklId.toString(), detail.slug))
                add(ExternalIdRef(MediaMetadataSources.TMDB, tmdbId.toString()))
                detail.imdbId?.takeIf { it.isNotBlank() }?.let { add(ExternalIdRef(MediaMetadataSources.IMDB, it)) }
            }
        return CatalogEnrichmentResult.Enriched(
            CanonicalMovieUpsert(
                source = MediaMetadataSources.SIMKL,
                externalIds = externalIds,
                releasedDate = detail.releasedDate,
                runtimeMinutes = detail.runtimeMinutes,
                director = detail.director,
                genres = detail.genres,
                overview = detail.overview,
                originalLanguage = detail.originalLanguage,
                country = detail.country,
                certification = detail.certification,
                backdropUrl =
                detail.fanartPath?.takeIf { it.isNotBlank() }?.let { "$SIMKL_FANART_BASE/${it}_mobile.webp" },
                posterUrl = detail.posterPath?.takeIf { it.isNotBlank() }?.let { "$SIMKL_POSTER_BASE/${it}_w.webp" },
                logoUrl = detail.logoPath?.takeIf { it.isNotBlank() }?.let { "$SIMKL_LOGO_BASE/${it}_w.avif" },
                youtubeTrailerKey = detail.youtubeTrailerKey,
                authoritativeCoreFields = false,
                schemaVersion = SIMKL_SCHEMA_VERSION,
            ),
        )
    }
}
