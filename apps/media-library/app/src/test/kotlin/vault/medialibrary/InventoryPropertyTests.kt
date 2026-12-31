package vault.medialibrary

import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.queryForObject
import vault.medialibrary.inventory.InventoryItem
import vault.medialibrary.inventory.ScanAttempt
import vault.medialibrary.inventory.ScanPolicy
import vault.medialibrary.inventory.ScanScope
import vault.medialibrary.inventory.StaleInventoryScanException
import vault.medialibrary.inventory.persistence.InventoryScanRepository
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.assertIs

internal class InventoryPropertyTests : ApplicationIntegrationTest() {
    @Autowired lateinit var inventory: InventoryScanRepository

    @Test
    fun `newer attempts always fence older writes while preserving the complete source name`() {
        Browser().login()
        val policy =
            ScanPolicy(
                pageSize = 10,
                attemptTimeout = Duration.ofSeconds(30),
                totalTimeout = Duration.ofSeconds(60),
                heartbeatTimeout = Duration.ofSeconds(5),
                maxAttempts = 2,
                cleanupTimeout = Duration.ofMinutes(2),
            )
        runBlocking {
            checkAll(40, Arb.int(2..100), Arb.string(0..100)) { number, suffix ->
                val request = inventory.request(localUserId(), connectionId(), policy)
                val scope = ScanScope(request, inventory.allocateEpoch())
                inventory.initialize(scope)
                val deadline = Instant.now().plusSeconds(60)
                val old = assertIs<ScanAttempt>(inventory.begin(scope, 1, deadline))
                val current = assertIs<ScanAttempt>(inventory.begin(scope, number, deadline))
                val name = "原始 [$suffix] 狂野时代"
                val source =
                    InventoryItem(
                        sourceId = UUID.randomUUID().toString(),
                        name = name,
                        infoHash = "synthetic-hash",
                        sizeBytes = 1,
                        available = true,
                        addedAt = Instant.parse("2025-01-01T00:00:00Z"),
                    )
                inventory.stagePage(current, listOf(source))
                assertThatThrownBy {
                    inventory.stagePage(old, listOf(source))
                }.isInstanceOf(StaleInventoryScanException::class.java)
                inventory.publish(current, expectedDownloads = 1)
                inventory.close(scope)
                assertThat(
                    jdbc.queryForObject<String>(
                        "SELECT name FROM inventory_entry WHERE source_id = ?",
                        source.sourceId,
                    ),
                ).isEqualTo(name)
            }
        }
    }
}
