package vault.medialibrary.sync

import io.github.oshai.kotlinlogging.KotlinLogging
import io.temporal.activity.ActivityInterface
import org.springframework.stereotype.Component
import vault.medialibrary.CanonicalMediaStore
import vault.medialibrary.CatalogEnricher
import vault.medialibrary.CatalogEnrichmentResult
import vault.medialibrary.MediaCatalog
import vault.medialibrary.connection.ExpiredAuthorizationCleaner
import vault.medialibrary.inventory.InventoryRepository
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore

private val logger = KotlinLogging.logger {}
private const val SIMKL_BACKFILL_SCHEMA_VERSION = 2
private const val SIMKL_BACKFILL_CONCURRENCY = 4

@ActivityInterface
interface MaintenanceActivities {
    fun purgeExpiredAuthorizations(): Int

    fun purgeStaleEntries(batchSize: Int): Int

    fun backfillSimklMediaBatch(batchSize: Int): Int
}

@Component("maintenanceActivities")
internal class MaintenanceActivitiesImpl(
    private val cleaners: List<ExpiredAuthorizationCleaner>,
    private val inventory: InventoryRepository,
    private val canonicalMedia: CanonicalMediaStore,
    private val enricher: CatalogEnricher,
    private val catalog: MediaCatalog,
) : MaintenanceActivities {
    override fun purgeExpiredAuthorizations(): Int {
        val removed = cleaners.sumOf { it.deleteExpired() }
        if (removed > 0) {
            logger.atInfo {
                message = "Expired device authorizations purged"
                payload = mapOf("count" to removed)
            }
        }
        return removed
    }

    override fun purgeStaleEntries(batchSize: Int): Int {
        val removed = inventory.purgeStaleEntries(batchSize)
        if (removed > 0) {
            logger.atInfo {
                message = "Stale debrid entries purged"
                payload = mapOf("count" to removed)
            }
        }
        return removed
    }

    override fun backfillSimklMediaBatch(batchSize: Int): Int {
        val candidates = canonicalMedia.findUnenrichedBySimkl(SIMKL_BACKFILL_SCHEMA_VERSION, batchSize)
        if (candidates.isEmpty()) {
            return 0
        }
        val semaphore = Semaphore(SIMKL_BACKFILL_CONCURRENCY)
        Executors.newVirtualThreadPerTaskExecutor().use { executor ->
            val futures =
                candidates.map { candidate ->
                    executor.submit {
                        semaphore.acquire()
                        try {
                            when (val result = enricher.enrichMovieByTmdbId(candidate.tmdbId)) {
                                is CatalogEnrichmentResult.Enriched -> {
                                    val enrichment = result.upsert
                                    val resolvedBackdrop =
                                        enrichment.backdropUrl ?: if (candidate.hasLegacyFanartBackdrop) {
                                            runCatching { catalog.canonicalMovie(candidate.tmdbId).backdropUrl }
                                                .getOrNull()
                                        } else {
                                            null
                                        }
                                    val upsertedId =
                                        canonicalMedia.upsertMovie(
                                            enrichment.copy(
                                                backdropUrl = resolvedBackdrop,
                                                schemaVersion = SIMKL_BACKFILL_SCHEMA_VERSION,
                                            ),
                                        )
                                    if (upsertedId != candidate.mediaId ||
                                        (candidate.hasLegacyFanartBackdrop && resolvedBackdrop == null)
                                    ) {
                                        canonicalMedia.markSimklSyncAttempted(
                                            candidate.mediaId,
                                            SIMKL_BACKFILL_SCHEMA_VERSION,
                                            resolvedBackdrop,
                                        )
                                    }
                                }

                                CatalogEnrichmentResult.NotFound -> {
                                    val fallbackBackdrop =
                                        if (candidate.hasLegacyFanartBackdrop) {
                                            runCatching { catalog.canonicalMovie(candidate.tmdbId).backdropUrl }
                                                .getOrNull()
                                        } else {
                                            null
                                        }
                                    canonicalMedia.markSimklSyncAttempted(
                                        candidate.mediaId,
                                        SIMKL_BACKFILL_SCHEMA_VERSION,
                                        fallbackBackdrop,
                                    )
                                }

                                CatalogEnrichmentResult.Unavailable -> {
                                    error(
                                        "Simkl catalog enrichment unavailable for tmdbId=${candidate.tmdbId}; " +
                                            "retrying batch via Temporal",
                                    )
                                }
                            }
                        } finally {
                            semaphore.release()
                        }
                    }
                }
            futures.forEach { future ->
                try {
                    future.get()
                } catch (ex: ExecutionException) {
                    throw ex.cause ?: ex
                }
            }
        }
        logger.atInfo {
            message = "Simkl canonical media backfill batch completed"
            payload = mapOf("processed" to candidates.size)
        }
        return candidates.size
    }
}
