package vault.medialibrary.inventory

import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Service
import vault.medialibrary.DebridInventoryPage
import vault.medialibrary.connection.InventorySource
import java.time.Instant

private val logger = KotlinLogging.logger {}
private const val DOWNLOADED_STATUS = "downloaded"

private sealed interface ScanStep {
    data class Continue(val next: ScanProgress) : ScanStep

    data class Complete(val observed: Long) : ScanStep
}

private data class ScanProgress(
    val expected: Long? = null,
    val observed: Long = 0L,
    val page: Int = 1,
) {
    fun advance(response: DebridInventoryPage, pageSize: Int): ScanStep {
        val nextExpected =
            if (response.totalCount != null) {
                if (expected != null && response.totalCount != expected) {
                    throw UnstableInventory()
                }
                response.totalCount
            } else {
                expected
            }
        val nextObserved = Math.addExact(observed, response.entries.size.toLong())
        val complete =
            if (nextExpected != null) {
                nextObserved == nextExpected
            } else {
                response.entries.size < pageSize
            }
        if ((nextExpected != null && nextObserved > nextExpected) ||
            (response.entries.size < pageSize && !complete)
        ) {
            throw UnstableInventory()
        }
        return if (complete) {
            ScanStep.Complete(nextObserved)
        } else {
            ScanStep.Continue(
                ScanProgress(
                    expected = nextExpected,
                    observed = nextObserved,
                    page = Math.incrementExact(page),
                ),
            )
        }
    }
}

@Service
class InventoryScanner(
    private val inventory: InventoryRepository,
    private val provider: InventorySource,
) {
    fun scan(scope: ScanScope, number: Int, deadline: Instant, checkpoint: () -> Unit): Long {
        val attempt = inventory.begin(scope, number, deadline) ?: return 0L
        val request = scope.request
        var progress = ScanProgress()
        val totalObserved: Long
        while (true) {
            checkpoint()
            val response =
                provider.listPage(
                    userId = request.userId,
                    connectionId = request.connectionId,
                    page = progress.page,
                    limit = request.policy.pageSize,
                    authorizationGeneration = request.authorizationGeneration,
                )
            checkpoint()
            val step = progress.advance(response, request.policy.pageSize)
            val observedAfterPage =
                when (step) {
                    is ScanStep.Continue -> step.next.observed
                    is ScanStep.Complete -> step.observed
                }
            val (downloaded, skipped) = response.entries.partition { it.status == DOWNLOADED_STATUS }
            if (skipped.isNotEmpty()) {
                logger.atInfo {
                    message = "Skipped non-downloaded inventory entries"
                    payload =
                        mapOf(
                            "connectionId" to request.connectionId,
                            "epoch" to scope.epoch,
                            "attempt" to number,
                            "page" to progress.page,
                            "skippedCount" to skipped.size,
                            "statuses" to skipped.groupingBy { it.status }.eachCount(),
                        )
                }
            }
            inventory.savePage(attempt, downloaded)
            logger.atInfo {
                message = "Inventory scan page stored"
                payload =
                    mapOf(
                        "connectionId" to request.connectionId,
                        "epoch" to scope.epoch,
                        "attempt" to number,
                        "page" to progress.page,
                        "observed" to observedAfterPage,
                    )
            }
            checkpoint()
            when (step) {
                is ScanStep.Complete -> {
                    totalObserved = step.observed
                    break
                }

                is ScanStep.Continue -> {
                    progress = step.next
                }
            }
        }
        checkpoint()
        val removed = inventory.finish(attempt)
        logger.atInfo {
            message = "Inventory scan completed"
            payload =
                mapOf(
                    "connectionId" to request.connectionId,
                    "epoch" to scope.epoch,
                    "attempt" to number,
                    "observed" to totalObserved,
                    "removed" to removed,
                )
        }
        return removed
    }
}
