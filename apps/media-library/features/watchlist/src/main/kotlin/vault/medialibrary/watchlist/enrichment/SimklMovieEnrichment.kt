package vault.medialibrary.watchlist.enrichment

import com.google.common.cache.CacheBuilder
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.core.task.AsyncTaskExecutor
import org.springframework.stereotype.Service
import vault.medialibrary.catalog.MetadataSource
import vault.medialibrary.catalog.MovieCatalog
import vault.medialibrary.catalog.MovieContribution
import vault.medialibrary.catalog.identity.MovieConflictException
import vault.medialibrary.catalog.metadata.MovieMetadata
import vault.medialibrary.simkl.catalog.SimklCatalogClient
import vault.medialibrary.simkl.catalog.SimklMovieDetail
import vault.medialibrary.watchlist.WatchlistProperties
import vault.medialibrary.watchlist.query.WatchlistQueries
import vault.medialibrary.watchlist.simkl.SIMKL_METADATA_SCHEMA_VERSION
import vault.medialibrary.watchlist.simkl.SimklMovieUrls
import vault.medialibrary.watchlist.simkl.simklMovieIdentifiers
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore

private val logger = KotlinLogging.logger {}

@Service
class SimklMovieEnrichment(
    settings: WatchlistProperties,
    private val catalog: SimklCatalogClient,
    private val movieCatalog: MovieCatalog,
    private val queries: WatchlistQueries,
    @Qualifier("applicationTaskExecutor")
    private val executor: AsyncTaskExecutor,
) {
    private val detailSemaphore = Semaphore(settings.detailConcurrency)

    private val running = ConcurrentHashMap<Long, CompletableFuture<Boolean>>()
    private val missing = cooldown(settings.metadata.missing)
    private val failed = cooldown(settings.metadata.failed)

    private fun cooldown(duration: Duration) = CacheBuilder
        .newBuilder()
        .maximumSize(10_000)
        .expireAfterWrite(duration)
        .build<Long, Boolean>()

    fun enrich(userId: UUID, ids: Set<UUID>): CompletableFuture<Int> {
        val tasks = queries.missingMovieDetails(userId, ids).map(::schedule)
        return CompletableFuture.allOf(*tasks.toTypedArray()).thenApply { tasks.count { it.join() } }
    }

    private fun schedule(id: Long): CompletableFuture<Boolean> {
        val task = running.computeIfAbsent(id) {
            executor.submitCompletable<Boolean> {
                if (missing.getIfPresent(id) != null || failed.getIfPresent(id) != null) {
                    return@submitCompletable false
                }
                detailSemaphore.acquire()
                try {
                    fetchAndStore(id)
                } finally {
                    detailSemaphore.release()
                }
            }
        }
        return task.whenComplete { _, _ -> running.remove(id, task) }
    }

    private fun fetchAndStore(id: Long): Boolean {
        val detail = try {
            catalog.fetchMovieDetail(id)
        } catch (ex: RuntimeException) {
            failed.put(id, true)
            logger.atDebug {
                message = "Simkl movie detail fetch failed"
                payload = mapOf("simklId" to id, "errorType" to ex.javaClass.simpleName)
            }
            return false
        }
        if (detail == null) {
            missing.put(id, true)
            return false
        }
        return try {
            movieCatalog.contribute(
                detail.contribution(),
            )
            true
        } catch (_: MovieConflictException) {
            failed.put(id, true)
            logger.warn { "Skipping conflicting Simkl movie details" }
            false
        }
    }
}

fun SimklMovieDetail.contribution() = MovieContribution(
    source = MetadataSource.SIMKL,
    identifiers = simklMovieIdentifiers(simklId, tmdbId, imdbId),
    metadata = MovieMetadata(
        title = title, year = year,
        releasedDate = releasedDate,
        runtimeMinutes = runtimeMinutes,
        director = director,
        genres = genres,
        overview = overview,
        originalLanguage = originalLanguage,
        country = country,
        certification = certification,
        backdropUrl = SimklMovieUrls.backdrop(fanartPath),
        posterUrl = SimklMovieUrls.poster(posterPath),
        logoUrl = SimklMovieUrls.logo(logoPath),
        youtubeTrailerKey = youtubeTrailerKey,
    ),
    simklSlug = slug,
    schemaVersion = SIMKL_METADATA_SCHEMA_VERSION,
)
