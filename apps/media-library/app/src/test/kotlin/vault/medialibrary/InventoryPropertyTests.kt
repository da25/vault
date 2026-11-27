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
import vault.medialibrary.inventory.InventoryRepository
import vault.medialibrary.inventory.ScanPolicy
import vault.medialibrary.inventory.ScanScope
import vault.medialibrary.inventory.StaleInventoryScan
import vault.medialibrary.provider.DebridInventoryEntry
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.assertNotNull

internal class InventoryPropertyTests : ApplicationIntegrationTest() {
    @Autowired lateinit var inventory: InventoryRepository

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
                val old = assertNotNull(inventory.begin(scope, 1, deadline))
                val current = assertNotNull(inventory.begin(scope, number, deadline))
                val name = "原始 [$suffix] 狂野时代"
                val source =
                    DebridInventoryEntry(
                        sourceId = UUID.randomUUID().toString(),
                        name = name,
                        hash = "synthetic-hash",
                        sizeBytes = 1,
                        status = "downloaded",
                        addedAt = Instant.parse("2025-01-01T00:00:00Z"),
                    )
                inventory.savePage(current, listOf(source))
                assertThatThrownBy {
                    inventory.savePage(old, listOf(source))
                }.isInstanceOf(StaleInventoryScan::class.java)
                inventory.finish(current)
                inventory.close(scope)
                assertThat(
                    jdbc.queryForObject<String>(
                        "SELECT name FROM debrid_entry WHERE source_id = ?",
                        source.sourceId,
                    ),
                ).isEqualTo(name)
            }
        }
    }
}
