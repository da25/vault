package vault.medialibrary.integrations.media

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import vault.medialibrary.library.LibraryMovieNotFoundException
import vault.medialibrary.library.query.LibraryQueries
import vault.medialibrary.tmdb.CastMember
import vault.medialibrary.tmdb.TmdbClient
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

data class RecommendedMovie(
    val simklId: Long,
    val slug: String?,
    val title: String,
    val year: Int?,
    val backdropUrl: String?,
    val logoUrl: String?,
)

data class RelatedMovies(
    val recommendations: List<RecommendedMovie> = emptyList(),
    val similar: List<RecommendedMovie> = emptyList(),
)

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
    private val media: LibraryQueries,
    private val enricher: MovieLookup,
    private val catalog: TmdbClient,
) {
    private val log = LoggerFactory.getLogger(MediaEnrichmentService::class.java)
    private val cache = ConcurrentHashMap<UUID, CachedEnrichment>()

    fun getEnrichment(mediaId: UUID): MediaEnrichment {
        val externalIds = media.findExternalIds(mediaId) ?: throw LibraryMovieNotFoundException()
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
                                        "Failed fetching TMDB cast for media={} tmdbId={} failure={}",
                                        mediaId,
                                        tmdbId,
                                        it.javaClass.simpleName,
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
                                        "Failed fetching Simkl related movies for media={} simklId={} failure={}",
                                        mediaId,
                                        simklId,
                                        it.javaClass.simpleName,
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
