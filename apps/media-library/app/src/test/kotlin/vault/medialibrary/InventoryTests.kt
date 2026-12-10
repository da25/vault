package vault.medialibrary

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.queryForObject
import org.springframework.web.client.RestClientException
import vault.medialibrary.connection.ConnectionNotFound
import vault.medialibrary.connection.ConnectionReauthorizationRequired
import vault.medialibrary.inventory.InventoryNotDownloaded
import vault.medialibrary.inventory.InventoryRepository
import vault.medialibrary.inventory.InventoryScanner
import vault.medialibrary.inventory.ScanAttempt
import vault.medialibrary.inventory.ScanPolicy
import vault.medialibrary.inventory.ScanScope
import vault.medialibrary.inventory.StaleInventoryScan
import vault.medialibrary.inventory.UnstableInventory
import vault.medialibrary.realdebrid.RealDebridFailure
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID
import kotlin.test.assertFailsWith

internal class InventoryTests : ApplicationIntegrationTest() {
    @Autowired lateinit var inventory: InventoryRepository

    @Autowired lateinit var scanner: InventoryScanner

    @Test
    fun `a stale scan cannot issue HTTP requests with reauthorized credentials`() {
        Browser().login()
        val request = scope().request
        Browser().login()
        assertFailsWith<ConnectionReauthorizationRequired> {
            torrents.torrents(request.userId, request.connectionId, 1, 1, request.authorizationGeneration)
        }
        assertThat(provider.torrentCalls.get()).isZero()
    }

    @Test
    fun `application database connections have bounded statement and lock waits`() {
        assertThat(jdbc.queryForObject<String>("SHOW statement_timeout")).isEqualTo("30s")
        assertThat(jdbc.queryForObject<String>("SHOW lock_timeout")).isEqualTo("5s")
    }

    @Test
    fun `complete scans preserve source fields UUIDs and existing data across successive scans`() {
        Browser().login()
        val first = scope()
        scan(first)
        val before = rows()
        assertThat(before.size).isEqualTo(3)
        assertThat(before.all { (it["id"] as UUID).version() == 7 }).isTrue()
        assertThat(before[0]["source_id"]).isEqualTo("42-torrent-1")
        assertThat(before[0]["name"]).isEqualTo("原始 Title 1 (2025)")
        assertThat(before[0]["hash"]).isEqualTo("0123456789012345678901234567890123456789")
        assertThat(before[0]["size_bytes"]).isEqualTo(7577983069L)
        assertThat(before[0]["status"]).isEqualTo("downloaded")
        val added =
            jdbc.queryForObject<OffsetDateTime>(
                "SELECT added_at FROM debrid_entry WHERE id = ?",
                before[0]["id"],
            )!!
        assertThat(added.toInstant()).isEqualTo(Instant.parse("2025-01-01T00:00:00Z"))
        jdbc.update("UPDATE debrid_entry SET name = ? WHERE id = ?", "Retain stored source data", before[0]["id"])
        val retained = rows().map { it["id"] to it["name"] }
        scan(scope())
        assertThat(rows().map { it["id"] to it["name"] }).isEqualTo(retained)
        assertFailsWith<StaleInventoryScan> { inventory.begin(first, 2, Instant.now().plusSeconds(30)) }
    }

    @Test
    fun `source metadata is first observed while presence advances on each completed scan`() {
        Browser().login()
        val original = begin(scope())
        inventory.savePage(original, listOf(source("stable", "First original name", 10)))
        inventory.finish(original)
        inventory.close(original.scope)
        val before = rows().single()
        val refreshed = begin(scope())
        inventory.savePage(refreshed, listOf(source("stable", "Provider renamed it", 20)))
        inventory.finish(refreshed)
        inventory.close(refreshed.scope)
        val after = rows().single()
        assertThat(after["id"]).isEqualTo(before["id"])
        assertThat(after["name"]).isEqualTo("First original name")
        assertThat(after["size_bytes"]).isEqualTo(10L)
        assertThat(after["last_seen_scan_id"]).isEqualTo(refreshed.id).isNotEqualTo(before["last_seen_scan_id"])
    }

    @Test
    fun `scan skips non-downloaded entries without failing the sync`() {
        Browser().login()
        val current = scope()
        provider.downloadingTorrent = true
        scan(current, 1)
        assertThat(rows().map { it["source_id"] }).isEqualTo(listOf("42-torrent-1", "42-torrent-3"))
    }

    @Test
    fun `failed later page retains inventory and a fresh attempt fences the old marker`() {
        Browser().login()
        val current = scope()
        val old = begin(current)
        inventory.savePage(old, listOf(source("old")))
        assertFailsWith<InventoryNotDownloaded> {
            inventory.savePage(old, listOf(source("unfinished").copy(status = "error")))
        }
        provider.repeatedTorrent = true
        assertFailsWith<RuntimeException> { scan(current, 2) }
        assertThat(rows().any { it["source_id"] == "old" }).isTrue()
        assertFailsWith<StaleInventoryScan> { inventory.finish(old) }
        provider.repeatedTorrent = false
        scan(current, 3)
        assertThat(rows().map { it["source_id"] }).isEqualTo(listOf("42-torrent-1", "42-torrent-2", "42-torrent-3"))
        assertThat(inventory.begin(current, 4, Instant.now().plusSeconds(30))).isNull()
    }

    @Test
    fun `lost page acknowledgement restarts from page one without replacing local row IDs`() {
        Browser().login()
        val current = scope()
        val old = begin(current)
        inventory.savePage(old, listOf(source("42-torrent-1")))
        val id = rows().single()["id"]
        scan(current, 2)
        assertThat(rows()[0]["id"]).isEqualTo(id)
        assertThat(rows().size).isEqualTo(3)
        assertFailsWith<StaleInventoryScan> { inventory.savePage(old, listOf(source("late"))) }
    }

    @Test
    fun `cross-page repeated IDs roll back the new page and never delete prior inventory`() {
        Browser().login()
        val current = scope()
        val attempt = begin(current)
        inventory.savePage(attempt, listOf(source("A")))
        assertFailsWith<UnstableInventory> { inventory.savePage(attempt, listOf(source("A"), source("B"))) }
        assertThat(rows().map { it["source_id"] }).isEqualTo(listOf("A"))
    }

    @Test
    fun `expired attempts closed scopes and older epochs cannot mutate or revoke newer work`() {
        Browser().login()
        val first = scope()
        val attempt = begin(first)
        jdbc.update("UPDATE debrid_connection SET scan_lease_until = CURRENT_TIMESTAMP - INTERVAL '1 second'")
        assertFailsWith<StaleInventoryScan> { inventory.savePage(attempt, listOf(source("A"))) }
        assertFailsWith<StaleInventoryScan> { inventory.finish(attempt) }
        val second = scope()
        inventory.close(first)
        val fresh = begin(second)
        inventory.savePage(fresh, listOf(source("B")))
        assertFailsWith<StaleInventoryScan> { inventory.initialize(first) }
        inventory.close(second)
        assertFailsWith<StaleInventoryScan> { inventory.savePage(fresh, listOf(source("C"))) }
        assertThat(rows().map { it["source_id"] }).isEqualTo(listOf("B"))
    }

    @Test
    fun `reauthorization changes generation and fences in-flight writes without changing connection ID`() {
        val browser = Browser()
        browser.login()
        val current = scope()
        val attempt = begin(current)
        val connectionId = connectionId()
        Browser().login()
        assertThat(connectionId()).isEqualTo(connectionId)
        val newer = inventory.request(localUserId(), connectionId, policy())
        assertThat(newer.authorizationGeneration).isNotEqualTo(current.request.authorizationGeneration)
        assertFailsWith<StaleInventoryScan> { inventory.savePage(attempt, listOf(source("A"))) }
        assertFailsWith<StaleInventoryScan> { inventory.finish(attempt) }
    }

    @Test
    fun `source IDs and hashes are connection-scoped and successful empty scan deletes only its connection`() {
        Browser().login(42)
        val first = scope()
        Browser().login(84)
        val otherId = connectionId(84)
        val otherUser =
            jdbc.queryForObject<UUID>(
                "SELECT user_id FROM service_connection WHERE id = ?",
                otherId,
            )!!
        val second = scope(otherUser, otherId)
        provider.sharedSourceIds = true
        scan(first)
        scan(second)
        assertThat(rows().size).isEqualTo(3)
        val otherRows = rows(otherId)
        assertThat(otherRows.size).isEqualTo(3)
        provider.torrentStatus = 204
        scan(scope())
        assertThat(inventory.purgeStaleEntries(500)).isEqualTo(3)
        assertThat(rows()).isEmpty()
        assertThat(rows(otherId)).isEqualTo(otherRows)
    }

    @Test
    fun `ownership failures precede provider access and no selected connection affects another user`() {
        Browser().login(42)
        val user = localUserId()
        val id = connectionId()
        Browser().login(84)
        val other =
            jdbc.queryForObject<UUID>(
                "SELECT user_id FROM service_connection WHERE external_account_id = '84'",
            )!!
        assertFailsWith<ConnectionNotFound> { inventory.request(other, id, policy()) }
        assertFailsWith<ConnectionNotFound> { inventory.request(user, UUID.randomUUID(), policy()) }
        assertThat(provider.torrentCalls.get()).isEqualTo(0)
    }

    @Test
    fun `database enforces atomic page constraints and preserves names and nullable completion`() {
        Browser().login()
        val attempt = begin(scope())
        assertFailsWith<DataIntegrityViolationException> {
            inventory.savePage(attempt, listOf(source("A"), source("B", size = -1)))
        }
        assertThat(rows()).isEmpty()
        inventory.savePage(attempt, listOf(source("A", name = "  狂野时代 (2025)  ")))
        assertThat(rows().single()["name"]).isEqualTo("  狂野时代 (2025)  ")
        assertThat(rows().single()["completed_at"]).isNull()
        assertFailsWith<DataIntegrityViolationException> {
            jdbc.update("UPDATE debrid_entry SET status = 'downloading'")
        }
        assertFailsWith<DataIntegrityViolationException> {
            jdbc.update("UPDATE debrid_connection SET scan_id = NULL")
        }
    }

    @Test
    fun `provider errors duplicate responses and inconsistent totals cannot authorize deletion`() {
        Browser().login()
        val current = scope()
        inventory.savePage(begin(current), listOf(source("retained")))
        provider.torrentStatus = 503
        assertFailsWith<RestClientException> { scan(current, 2) }
        provider.torrentStatus = 200
        provider.repeatedTorrent = true
        assertFailsWith<UnstableInventory> { scan(current, 3) }
        provider.repeatedTorrent = false
        provider.totalCountHeader = "4"
        assertFailsWith<UnstableInventory> { scan(current, 4) }
        assertThat(rows().any { it["source_id"] == "retained" }).isTrue()
        inventory.close(current)
    }

    @Test
    fun `without totals exact-multiple scans read the final empty page and complete safely`() {
        Browser().login()
        provider.totalCountHeader = null
        provider.missingEnded = true
        scan(scope())
        assertThat(provider.torrentCalls.get()).isEqualTo(4)
        assertThat(rows().size).isEqualTo(3)
        assertThat(rows().all { it["completed_at"] == null }).isTrue()
    }

    @Test
    fun `duplicates within one page fail before writing`() {
        Browser().login()
        val request = inventory.request(localUserId(), connectionId(), policy().copy(pageSize = 100))
        val current = ScanScope(request, inventory.allocateEpoch()).also(inventory::initialize)
        provider.repeatedTorrent = true
        assertFailsWith<RealDebridFailure> { scan(current) }
        assertThat(rows()).isEmpty()
        inventory.close(current)
    }

    private fun policy() = ScanPolicy(
        pageSize = 1,
        attemptTimeout = Duration.ofSeconds(30),
        totalTimeout = Duration.ofSeconds(120),
        heartbeatTimeout = Duration.ofSeconds(5),
        maxAttempts = 3,
        cleanupTimeout = Duration.ofMinutes(2),
    )

    private fun scope(userId: UUID = localUserId(), id: UUID = connectionId()): ScanScope =
        ScanScope(inventory.request(userId, id, policy()), inventory.allocateEpoch()).also(inventory::initialize)

    private fun begin(scope: ScanScope): ScanAttempt = inventory.begin(scope, 1, Instant.now().plusSeconds(30))!!

    private fun scan(scope: ScanScope, number: Int = 1) = scanner.scan(scope, number, Instant.now().plusSeconds(30)) {}

    private fun rows(id: UUID = connectionId()): List<Map<String, Any?>> =
        jdbc.queryForList("SELECT * FROM debrid_entry WHERE connection_id = ? ORDER BY source_id", id)

    private fun source(id: String, name: String = id, size: Long = 1) = DebridInventoryEntry(
        sourceId = id,
        name = name,
        hash = "identical-hash",
        sizeBytes = size,
        status = "downloaded",
        addedAt = Instant.parse("2025-01-01T00:00:00Z"),
    )
}
