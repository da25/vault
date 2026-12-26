package vault.medialibrary.sync

import io.github.oshai.kotlinlogging.KotlinLogging
import io.temporal.activity.ActivityInterface
import org.springframework.stereotype.Component
import vault.medialibrary.CanonicalMediaStore
import vault.medialibrary.CatalogEnricher
import vault.medialibrary.MediaCatalog
import vault.medialibrary.connection.ExpiredAuthorizationCleaner
import vault.medialibrary.inventory.InventoryRepository
import java.util.concurrent.Executors

private val logger = KotlinLogging.logger {}
private const val SIMKL_BACKFILL_SCHEMA_VERSION = 1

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
        Executors.newVirtualThreadPerTaskExecutor().use { executor ->
            val futures =
                candidates.map { candidate ->
                    executor.submit {
                        val enrichment = enricher.enrichMovieByTmdbId(candidate.tmdbId)
                        if (enrichment != null) {
                            val resolvedBackdrop =
                                enrichment.backdropUrl ?: if (candidate.hasLegacyFanartBackdrop) {
                                    runCatching { catalog.canonicalMovie(candidate.tmdbId).backdropUrl }.getOrNull()
                                } else {
                                    null
                                }
                            canonicalMedia.upsertMovie(enrichment.copy(backdropUrl = resolvedBackdrop))
                            if (candidate.hasLegacyFanartBackdrop && resolvedBackdrop == null) {
                                canonicalMedia.markSimklSyncAttempted(
                                    candidate.mediaId,
                                    SIMKL_BACKFILL_SCHEMA_VERSION,
                                    null,
                                )
                            }
                        } else {
                            val fallbackBackdrop =
                                if (candidate.hasLegacyFanartBackdrop) {
                                    runCatching { catalog.canonicalMovie(candidate.tmdbId).backdropUrl }.getOrNull()
                                } else {
                                    null
                                }
                            canonicalMedia.markSimklSyncAttempted(
                                candidate.mediaId,
                                SIMKL_BACKFILL_SCHEMA_VERSION,
                                fallbackBackdrop,
                            )
                        }
                    }
                }
            futures.forEach { it.get() }
        }
        logger.atInfo {
            message = "Simkl canonical media backfill batch completed"
            payload = mapOf("processed" to candidates.size)
        }
        return candidates.size
    }
}
