package vault.medialibrary.inventory.scan

import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Service
import vault.medialibrary.inventory.InventorySource
import vault.medialibrary.inventory.ScanAttempt
import vault.medialibrary.inventory.ScanScope
import vault.medialibrary.inventory.ScanStart
import vault.medialibrary.inventory.persistence.InventoryScanRepository
import java.time.Instant

private val logger = KotlinLogging.logger {}

@Service
class InventoryScanner(
    private val inventory: InventoryScanRepository,
    private val provider: InventorySource,
) {
    fun scan(scope: ScanScope, number: Int, deadline: Instant, checkpoint: () -> Unit): Long {
        val attempt = when (val start = inventory.begin(scope, number, deadline)) {
            is ScanStart.Published -> return start.removed
            is ScanAttempt -> start
        }
        val request = scope.request
        val progress = ScanProgress(request.policy.pageSize)
        do {
            checkpoint()
            val response = provider.listPage(
                userId = request.userId,
                connectionId = request.connectionId,
                page = progress.nextPage,
                limit = request.policy.pageSize,
                authorizationGeneration = request.authorizationGeneration,
            )
            checkpoint()
            val downloaded = progress.accept(response)
            inventory.stagePage(attempt, downloaded)
        } while (!progress.complete)
        checkpoint()
        val removed = inventory.publish(attempt, expectedDownloads = progress.downloaded)
        logger.atInfo {
            message = "Inventory scan published"
            payload = mapOf(
                "connectionId" to request.connectionId,
                "epoch" to scope.epoch,
                "attempt" to number,
                "observed" to progress.observed,
                "skippedCount" to progress.skipped,
                "removed" to removed,
            )
        }
        return removed
    }
}
