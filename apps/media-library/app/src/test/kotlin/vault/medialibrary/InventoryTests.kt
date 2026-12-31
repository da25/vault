package vault.medialibrary

import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.jooq.DSLContext
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.CannotAcquireLockException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.MediaType
import org.springframework.jdbc.core.queryForObject
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.client.RestClientException
import vault.medialibrary.connection.ConnectionNotFoundException
import vault.medialibrary.connection.ConnectionReauthorizationRequiredException
import vault.medialibrary.connection.LinkedAccount
import vault.medialibrary.connection.authorization.ProviderAuthorizationHandler
import vault.medialibrary.identification.evidence.ProviderSourceDetailsReader
import vault.medialibrary.integrations.InstalledServices
import vault.medialibrary.inventory.InventoryItem
import vault.medialibrary.inventory.InventoryPage
import vault.medialibrary.inventory.ProviderInventorySource
import vault.medialibrary.inventory.RoutingInventorySource
import vault.medialibrary.inventory.ScanAttempt
import vault.medialibrary.inventory.ScanPolicy
import vault.medialibrary.inventory.ScanScope
import vault.medialibrary.inventory.ScanStart
import vault.medialibrary.inventory.StaleInventoryScanException
import vault.medialibrary.inventory.UnstableInventoryException
import vault.medialibrary.inventory.persistence.InventoryCleanup
import vault.medialibrary.inventory.persistence.InventoryScanRepository
import vault.medialibrary.inventory.scan.InventoryScanner
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.library.LibraryFilter
import vault.medialibrary.library.query.LibraryQueries
import vault.medialibrary.playback.query.PlaybackQueries
import vault.medialibrary.realdebrid.client.RealDebridException
import vault.medialibrary.simkl.SimklProperties
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertFailsWith

internal class InventoryTests : ApplicationIntegrationTest() {
    @Autowired lateinit var cleanup: InventoryCleanup

    @Autowired lateinit var inventory: InventoryScanRepository

    @Autowired lateinit var scanner: InventoryScanner

    @Autowired lateinit var transactions: TransactionTemplate

    @Autowired lateinit var library: LibraryQueries

    @Autowired lateinit var playback: PlaybackQueries

    @Test
    fun `inventory without playback publishes a browsable copy but cannot issue a ticket`(
        @Autowired
        dsl: DSLContext,
    ) {
        val browser = Browser()
        val owner = browser.signIn().id
        browser.csrf()
        // Borrow the second provider ID only in this fixture. No Simkl endpoint is involved.
        val service = ServiceProvider.simkl
        val account = connections.linkInventoryAccount(service, owner, "test", byteArrayOf(1))
        val adapter = object : ProviderInventorySource {
            override val provider = service

            override fun listPage(connection: LinkedAccount, page: Int, limit: Int): InventoryPage {
                assertThat(connection.id).isEqualTo(account)
                return InventoryPage(listOf(source("example")), 1L)
            }
        }
        val evidence = mockk<ProviderSourceDetailsReader>()
        every { evidence.provider } returns service
        val authorization = mockk<ProviderAuthorizationHandler>()
        every { authorization.provider } returns service
        val sources = listOf(adapter)
        val services =
            InstalledServices(sources, listOf(evidence), emptyList(), SimklProperties(), listOf(authorization))
        val scans = InventoryScanRepository(dsl, services)
        val routed = InventoryScanner(scans, RoutingInventorySource(connections, sources))
        val movie = UUID.randomUUID()
        val copy = transactions.execute {
            val scope = ScanScope(scans.currentRequest(owner, account, policy()), scans.allocateEpoch())
            scans.initialize(scope)
            routed.scan(scope, 1, Instant.now().plusSeconds(30)) {}
            val entry = rows(account).single()["id"] as UUID
            jdbc.update("INSERT INTO media (id, type, title) VALUES (?, 'movie', 'Example')", movie)
            jdbc.update(
                """INSERT INTO entry_identification (entry_id, media_id, scan_epoch, model, prompt_version, evidence_summary)
                   VALUES (?, ?, ?, 'test', 'v1', 'synthetic')""",
                entry,
                movie,
                scope.epoch,
            )
            entry
        }
        assertThat(
            library
                .list(owner, LibraryFilter(), null, 20)
                .items
                .single()
                .id,
        ).isEqualTo(movie)
        assertThat(
            library
                .detail(owner, movie)
                .entries
                .single()
                .id,
        ).isEqualTo(copy)
        val response = browser.request(
            post("/api/playbacks").contentType(MediaType.APPLICATION_JSON).content("""{"copyId":"$copy"}"""),
        )
        assertThat(response).hasStatus(409)
        assertThat(response.response.contentAsString).contains("playback-unavailable")
    }

    @Test
    fun `returning and disappearing copies switch together only at publication`() {
        Browser().login()
        val owner = localUserId()
        val first = begin(scope())
        inventory.stagePage(first, listOf(source("A"), source("B")))
        inventory.publish(first, expectedDownloads = 2)
        val ids = rows().map { it["id"] as UUID }
        val movies = ids.map { entry ->
            val movie = UUID.randomUUID()
            jdbc.update("INSERT INTO media (id, type, title, year) VALUES (?, 'movie', 'Example', 2025)", movie)
            jdbc.update(
                """INSERT INTO entry_identification (entry_id, media_id, scan_epoch, model, prompt_version, evidence_summary)
                   VALUES (?, ?, ?, 'test', 'v1', 'synthetic')""",
                entry,
                movie,
                first.scope.epoch,
            )
            movie
        }
        fun assertVisible(index: Int) {
            assertThat(
                library.list(owner, LibraryFilter(), null, 20).items.map { it.id },
            ).containsExactly(movies[index])
            assertThat(playback.findOwnedCopy(owner, ids[index])).isNotNull()
            assertThat(playback.findOwnedCopy(owner, ids[1 - index])).isNull()
        }
        val second = begin(scope())
        inventory.stagePage(second, listOf(source("A")))
        assertThat(inventory.publish(second, expectedDownloads = 1)).isEqualTo(1L)
        assertVisible(0)

        val abandoned = begin(scope())
        inventory.stagePage(abandoned, listOf(source("B"), source("never-published")))
        assertVisible(0)
        assertThat(cleanup.purgeStaleEntries()).isZero()
        inventory.close(abandoned.scope)
        assertVisible(0)
        assertThat(staged()).isEmpty()

        val next = begin(scope())
        inventory.stagePage(next, listOf(source("B")))
        assertVisible(0)
        transactions.executeWithoutResult {
            assertThat(inventory.publish(next, expectedDownloads = 1)).isEqualTo(1L)
            // A separate connection still sees the old library until this transaction commits.
            Executors.newSingleThreadExecutor().use { reader ->
                reader.submit { assertVisible(0) }.get(5, TimeUnit.SECONDS)
            }
        }
        assertVisible(1)

        // Restoring A changes the library without any new identification or removal.
        val restored = begin(scope())
        inventory.stagePage(restored, listOf(source("A"), source("B")))
        assertThat(inventory.publish(restored, expectedDownloads = 2)).isZero()
        assertThat(library.list(owner, LibraryFilter(), null, 20).items.map { it.id })
            .containsExactlyInAnyOrderElementsOf(movies)
        assertThat(rows().map { it["id"] }).isEqualTo(ids)
        assertThat(staged()).isEmpty()
    }

    @Test
    fun `publication rollback leaves the previous snapshot and restores staging`() {
        Browser().login()
        scan(scope())
        val before = rows()
        val attempt = begin(scope())
        inventory.stagePage(attempt, listOf(source("replacement")))
        assertFailsWith<UnstableInventoryException> { inventory.publish(attempt, expectedDownloads = 2) }
        assertThat(rows()).isEqualTo(before)
        transactions.executeWithoutResult { transaction ->
            assertThat(inventory.publish(attempt, expectedDownloads = 1)).isEqualTo(3L)
            assertThat(staged()).isEmpty()
            transaction.setRollbackOnly()
        }
        assertThat(rows()).isEqualTo(before)
        assertThat(staged()).containsExactly("replacement")
        assertThat(inventory.publish(attempt, expectedDownloads = 1)).isEqualTo(3L)
        assertThat(inventory.publish(attempt, expectedDownloads = 1)).isEqualTo(3L)
    }

    @Test
    fun `purge skips a locked copy that reappears during cleanup`() {
        Browser().login()
        scan(scope())
        provider.torrentStatus = 204
        scan(scope())
        val account = connectionId()
        transactions.executeWithoutResult {
            val id = jdbc.queryForObject<UUID>(
                "SELECT id FROM inventory_entry WHERE account_id = ? ORDER BY id LIMIT 1 FOR UPDATE",
                account,
            )!!
            Executors.newSingleThreadExecutor().use { worker ->
                val count = worker.submit<Int> { cleanup.purgeStaleEntries(3) }
                assertThat(count.get(5, TimeUnit.SECONDS)).isEqualTo(2)
            }
            jdbc.update(
                """UPDATE inventory_entry SET last_seen_epoch =
                    (SELECT completed_epoch FROM inventory_sync WHERE account_id = ?) WHERE id = ?""",
                account,
                id,
            )
        }
        assertThat(cleanup.purgeStaleEntries(3)).isZero()
        assertThat(rows()).hasSize(1)
    }

    @Test
    fun `cleanup owns one batch until commit and returning copies can then publish again`() {
        Browser().login()
        val previous = scope()
        scan(previous)
        val entries = rows().map { it["id"] as UUID }
        val movie = UUID.randomUUID()
        jdbc.update("INSERT INTO media (id, type, title, year) VALUES (?, 'movie', 'Example', 2025)", movie)
        for (id in entries) {
            jdbc.update(
                """INSERT INTO entry_identification (entry_id, media_id, scan_epoch, model, prompt_version, evidence_summary)
                    VALUES (?, ?, ?, 'test', 'v1', 'synthetic')""",
                id,
                movie,
                previous.epoch,
            )
        }
        provider.torrentStatus = 204
        scan(scope())
        val next = ScanScope(previous.request, inventory.allocateEpoch())
        transactions.executeWithoutResult {
            assertThat(cleanup.purgeStaleEntries(2)).isEqualTo(2)
            assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM entry_identification")).isEqualTo(1)
            Executors.newSingleThreadExecutor().use { worker ->
                worker
                    .submit {
                        assertThat(cleanup.purgeStaleEntries(2)).isZero()
                        assertFailsWith<CannotAcquireLockException> {
                            transactions.executeWithoutResult {
                                jdbc.execute("SET LOCAL lock_timeout = '200ms'")
                                inventory.initialize(next)
                            }
                        }
                    }.get(5, TimeUnit.SECONDS)
            }
        }
        inventory.initialize(next)
        provider.torrentStatus = 200
        scan(next)
        assertThat(cleanup.purgeStaleEntries()).isZero()
        assertThat(rows()).hasSize(3)
        assertThat(rows().count { it["id"] in entries }).isEqualTo(1)
        assertThat(library.list(localUserId(), LibraryFilter(), null, 20).items.map { it.id }).containsExactly(movie)
    }

    @Test
    fun `a stale scan cannot issue HTTP requests with reauthorized credentials`() {
        Browser().login()
        val request = scope().request
        Browser().login()
        assertFailsWith<ConnectionReauthorizationRequiredException> {
            torrents.listPage(request.userId, request.connectionId, 1, 1, request.authorizationGeneration)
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
                "SELECT added_at FROM inventory_entry WHERE id = ?",
                before[0]["id"],
            )!!
        assertThat(added.toInstant()).isEqualTo(Instant.parse("2025-01-01T00:00:00Z"))
        jdbc.update("UPDATE inventory_entry SET name = ? WHERE id = ?", "Retain stored source data", before[0]["id"])
        val retained = rows().map { it["id"] to it["name"] }
        scan(scope())
        assertThat(rows().map { it["id"] to it["name"] }).isEqualTo(retained)
        assertFailsWith<StaleInventoryScanException> { inventory.begin(first, 2, Instant.now().plusSeconds(30)) }
    }

    @Test
    fun `source metadata is first observed while presence advances on each completed scan`() {
        Browser().login()
        val original = begin(scope())
        inventory.stagePage(original, listOf(source("stable", "First original name", 10)))
        inventory.publish(original, expectedDownloads = 1)
        inventory.close(original.scope)
        val before = rows().single()
        val refreshed = begin(scope())
        inventory.stagePage(refreshed, listOf(source("stable", "Provider renamed it", 20)))
        inventory.publish(refreshed, expectedDownloads = 1)
        inventory.close(refreshed.scope)
        val after = rows().single()
        assertThat(after["id"]).isEqualTo(before["id"])
        assertThat(after["name"]).isEqualTo("First original name")
        assertThat(after["size_bytes"]).isEqualTo(10L)
        assertThat(after["last_seen_epoch"]).isEqualTo(refreshed.scope.epoch).isNotEqualTo(before["last_seen_epoch"])
    }

    @Test
    fun `scan skips non-downloaded entries without failing the sync`() {
        Browser().login()
        scan(scope())
        val before = rows()
        provider.downloadingTorrent = true
        provider.repeatedTorrent = true
        val unstable = scope()
        assertFailsWith<UnstableInventoryException> { scan(unstable) }
        assertThat(rows()).isEqualTo(before)
        provider.repeatedTorrent = false
        assertThat(scan(unstable, 2)).isEqualTo(1L)
        assertThat(cleanup.purgeStaleEntries()).isEqualTo(1)
        assertThat(rows().map { it["source_id"] }).isEqualTo(listOf("42-torrent-1", "42-torrent-3"))
    }

    @Test
    fun `failed later page retains inventory and a fresh attempt fences the old marker`() {
        Browser().login()
        val current = scope()
        val old = begin(current)
        inventory.stagePage(old, listOf(source("old")))
        assertFailsWith<IllegalArgumentException> {
            inventory.stagePage(old, listOf(source("unfinished").copy(available = false)))
        }
        provider.repeatedTorrent = true
        assertFailsWith<RuntimeException> { scan(current, 2) }
        assertThat(rows()).isEmpty()
        assertThat(staged()).doesNotContain("old")
        assertFailsWith<StaleInventoryScanException> { inventory.publish(old, expectedDownloads = 1) }
        provider.repeatedTorrent = false
        scan(current, 3)
        assertThat(rows().map { it["source_id"] }).isEqualTo(listOf("42-torrent-1", "42-torrent-2", "42-torrent-3"))
        assertThat(inventory.begin(current, 4, Instant.now().plusSeconds(30))).isEqualTo(ScanStart.Published(0L))
    }

    @Test
    fun `lost page acknowledgement restarts from page one without replacing local row IDs`() {
        Browser().login()
        scan(scope())
        val id = rows().first()["id"]
        val current = scope()
        val old = begin(current)
        inventory.stagePage(old, listOf(source("42-torrent-1")))
        scan(current, 2)
        assertThat(rows()[0]["id"]).isEqualTo(id)
        assertThat(rows().size).isEqualTo(3)
        assertFailsWith<StaleInventoryScanException> { inventory.stagePage(old, listOf(source("late"))) }
    }

    @Test
    fun `cross-page repeated IDs roll back the new page and never delete prior inventory`() {
        Browser().login()
        val current = scope()
        val attempt = begin(current)
        inventory.stagePage(attempt, listOf(source("A")))
        assertFailsWith<UnstableInventoryException> { inventory.stagePage(attempt, listOf(source("A"), source("B"))) }
        assertThat(staged()).containsExactly("A")
        assertThat(rows()).isEmpty()
    }

    @Test
    fun `expired attempts closed scopes and older epochs cannot mutate or revoke newer work`() {
        Browser().login()
        val first = scope()
        val attempt = begin(first)
        jdbc.update("UPDATE inventory_sync SET scan_lease_until = CURRENT_TIMESTAMP - INTERVAL '1 second'")
        assertFailsWith<StaleInventoryScanException> { inventory.stagePage(attempt, listOf(source("A"))) }
        assertFailsWith<StaleInventoryScanException> { inventory.publish(attempt, expectedDownloads = 1) }
        val second = scope()
        inventory.close(first)
        val fresh = begin(second)
        inventory.stagePage(fresh, listOf(source("B")))
        assertFailsWith<StaleInventoryScanException> { inventory.initialize(first) }
        inventory.close(second)
        assertFailsWith<StaleInventoryScanException> { inventory.stagePage(fresh, listOf(source("C"))) }
        assertThat(staged()).isEmpty()
        assertThat(rows()).isEmpty()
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
        assertFailsWith<StaleInventoryScanException> { inventory.stagePage(attempt, listOf(source("A"))) }
        assertFailsWith<StaleInventoryScanException> { inventory.publish(attempt, expectedDownloads = 1) }
    }

    @Test
    fun `source IDs and hashes are connection-scoped and successful empty scan deletes only its connection`() {
        Browser().login(42)
        val first = scope()
        Browser().login(84)
        val otherId = connectionId(84)
        val otherUser =
            jdbc.queryForObject<UUID>(
                "SELECT user_id FROM linked_account WHERE id = ?",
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
        assertThat(cleanup.purgeStaleEntries(500)).isEqualTo(3)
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
                "SELECT user_id FROM linked_account WHERE external_account_id = '84'",
            )!!
        assertFailsWith<ConnectionNotFoundException> { inventory.request(other, id, policy()) }
        assertFailsWith<ConnectionNotFoundException> { inventory.request(user, UUID.randomUUID(), policy()) }
        assertThat(provider.torrentCalls.get()).isEqualTo(0)
    }

    @Test
    fun `database enforces atomic page constraints and preserves names and nullable completion`() {
        Browser().login()
        val attempt = begin(scope())
        assertFailsWith<DataIntegrityViolationException> {
            inventory.stagePage(attempt, listOf(source("A"), source("B", size = -1)))
        }
        assertThat(rows()).isEmpty()
        inventory.stagePage(attempt, listOf(source("A", name = "  狂野时代 (2025)  ")))
        inventory.publish(attempt, expectedDownloads = 1)
        assertThat(rows().single()["name"]).isEqualTo("  狂野时代 (2025)  ")
        assertThat(rows().single()["completed_at"]).isNull()
        assertFailsWith<DataIntegrityViolationException> {
            jdbc.update("UPDATE inventory_entry SET status = 'downloading'")
        }
        assertFailsWith<DataIntegrityViolationException> {
            jdbc.update("UPDATE inventory_sync SET scan_id = NULL")
        }
    }

    @Test
    fun `provider errors duplicate responses and inconsistent totals cannot authorize deletion`() {
        Browser().login()
        val original = begin(scope())
        inventory.stagePage(original, listOf(source("retained")))
        inventory.publish(original, expectedDownloads = 1)
        val before = rows()
        val current = scope()
        provider.torrentStatus = 503
        assertFailsWith<RestClientException> { scan(current, 2) }
        provider.torrentStatus = 200
        provider.repeatedTorrent = true
        assertFailsWith<UnstableInventoryException> { scan(current, 3) }
        provider.repeatedTorrent = false
        provider.totalCountHeader = "4"
        assertFailsWith<UnstableInventoryException> { scan(current, 4) }
        assertThat(rows()).isEqualTo(before)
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
        assertFailsWith<RealDebridException> { scan(current) }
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

    private fun begin(scope: ScanScope): ScanAttempt =
        inventory.begin(scope, 1, Instant.now().plusSeconds(30)) as ScanAttempt

    private fun scan(scope: ScanScope, number: Int = 1) = scanner.scan(scope, number, Instant.now().plusSeconds(30)) {}

    private fun staged(): List<String?> = jdbc.queryForList(
        "SELECT source_id FROM inventory_scan_item WHERE account_id = ? ORDER BY source_id",
        String::class.java,
        connectionId(),
    )

    private fun rows(id: UUID = connectionId()): List<Map<String, Any?>> =
        jdbc.queryForList("SELECT * FROM inventory_entry WHERE account_id = ? ORDER BY source_id", id)

    private fun source(id: String, name: String = id, size: Long = 1) = InventoryItem(
        sourceId = id,
        name = name,
        infoHash = "identical-hash",
        sizeBytes = size,
        available = true,
        addedAt = Instant.parse("2025-01-01T00:00:00Z"),
    )
}
