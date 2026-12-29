package vault.medialibrary.media

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import vault.medialibrary.CastMember
import vault.medialibrary.CatalogEnricher
import vault.medialibrary.MediaCatalog
import vault.medialibrary.RecommendedMovie
import vault.medialibrary.RelatedMovies
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

private val ENRICHMENT_TTL: Duration = Duration.ofHours(12)
private const val MAX_CACHE_ENTRIES = 2_000
private const val DEFAULT_CAST_LIMIT = 15
private const val DEFAULT_SIMILAR_LIMIT = 12

data class MediaEnrichment(
    val cast: List<CastMember> = emptyList(),
    val recommendations: List<RecommendedMovie> = emptyList(),
    val similar: List<RecommendedMovie> = emptyList(),
)

@Service
class MediaEnrichmentService(
    private val media: MediaRepository,
    private val enricher: CatalogEnricher,
    private val catalog: MediaCatalog,
) {
    private val log = LoggerFactory.getLogger(MediaEnrichmentService::class.java)
    private val cache = ConcurrentHashMap<UUID, CachedEnrichment>()

    fun getEnrichment(mediaId: UUID): MediaEnrichment {
        val externalIds = media.findExternalIds(mediaId) ?: throw MediaNotFound()
        val now = Instant.now()
        val cached = cache[mediaId]
        if (cached != null && now.isBefore(cached.expiresAt)) {
            return cached.value
        }

        val (castResult, relatedResult) =
            Executors.newVirtualThreadPerTaskExecutor().use { executor ->
                val castFuture =
                    executor.submit(
                        Callable {
                            val tmdbId = externalIds.tmdbId ?: return@Callable Result.success(emptyList())
                            runCatching { catalog.movieCast(tmdbId, DEFAULT_CAST_LIMIT) }
                                .onFailure {
                                    log.warn(
                                        "Failed fetching TMDB cast for media={} tmdbId={}",
                                        mediaId,
                                        tmdbId,
                                        it,
                                    )
                                }
                        },
                    )
                val relatedFuture =
                    executor.submit(
                        Callable {
                            val simklId = externalIds.simklId ?: return@Callable Result.success(RelatedMovies())
                            runCatching { enricher.movieRelated(simklId, DEFAULT_SIMILAR_LIMIT) }
                                .onFailure {
                                    log.warn(
                                        "Failed fetching Simkl related movies for media={} simklId={}",
                                        mediaId,
                                        simklId,
                                        it,
                                    )
                                }
                        },
                    )
                castFuture.get() to relatedFuture.get()
            }

        val related = relatedResult.getOrDefault(RelatedMovies())
        val enrichment =
            MediaEnrichment(
                cast = castResult.getOrDefault(emptyList()),
                recommendations = related.recommendations,
                similar = related.similar,
            )
        if (castResult.isSuccess && relatedResult.isSuccess) {
            putCache(mediaId, enrichment, now.plus(ENRICHMENT_TTL))
        }
        return enrichment
    }

    private fun putCache(mediaId: UUID, value: MediaEnrichment, expiresAt: Instant) {
        if (cache.size >= MAX_CACHE_ENTRIES) {
            val now = Instant.now()
            cache.entries.removeIf { now.isAfter(it.value.expiresAt) }
            if (cache.size >= MAX_CACHE_ENTRIES) {
                cache.clear()
            }
        }
        cache[mediaId] = CachedEnrichment(value, expiresAt)
    }

    private data class CachedEnrichment(
        val value: MediaEnrichment,
        val expiresAt: Instant,
    )
}
