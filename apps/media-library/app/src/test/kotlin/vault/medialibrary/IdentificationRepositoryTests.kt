package vault.medialibrary

import io.temporal.client.WorkflowOptions
import io.temporal.failure.ApplicationFailure
import io.temporal.testing.TestWorkflowEnvironment
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.queryForObject
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.transaction.support.TransactionTemplate
import vault.medialibrary.catalog.MetadataSource
import vault.medialibrary.catalog.MovieCatalog
import vault.medialibrary.catalog.MovieContribution
import vault.medialibrary.catalog.identity.ExternalMovieId
import vault.medialibrary.catalog.metadata.MovieMetadata
import vault.medialibrary.identification.Identification
import vault.medialibrary.identification.IdentificationCommand
import vault.medialibrary.identification.IdentificationOutcome
import vault.medialibrary.identification.IdentificationPolicy
import vault.medialibrary.identification.IdentificationWriteRejectedException
import vault.medialibrary.identification.UnresolvedReason
import vault.medialibrary.identification.VideoResolution
import vault.medialibrary.identification.persistence.IdentificationQueries
import vault.medialibrary.identification.persistence.IdentificationRepository
import vault.medialibrary.inventory.ScanPolicy
import vault.medialibrary.inventory.ScanScope
import vault.medialibrary.inventory.persistence.InventoryScanRepository
import vault.medialibrary.inventory.scan.InventoryScanner
import vault.medialibrary.library.LibraryFilter
import vault.medialibrary.library.LibrarySort
import vault.medialibrary.library.query.LibraryQueries
import vault.medialibrary.sync.SyncResult
import vault.medialibrary.sync.activities.IdentificationActivities
import vault.medialibrary.sync.workflows.IdentificationBatch
import vault.medialibrary.sync.workflows.IdentificationWorkflow
import vault.medialibrary.sync.workflows.IdentificationWorkflowImpl
import java.net.URI
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

internal class IdentificationRepositoryTests : ApplicationIntegrationTest() {
    @Autowired lateinit var transactions: TransactionTemplate

    @Autowired lateinit var inventory: InventoryScanRepository

    @Autowired lateinit var scanner: InventoryScanner

    @Autowired lateinit var queries: IdentificationQueries

    @Autowired lateinit var repository: IdentificationRepository

    @Autowired lateinit var policy: IdentificationPolicy

    @Autowired lateinit var scanPolicy: ScanPolicy

    @Autowired lateinit var library: LibraryQueries

    @Autowired lateinit var activities: IdentificationActivities

    @Autowired lateinit var model: TestIdentificationModel

    @Test
    fun `lost acceptance acknowledgement counts the decision once and retries without inference`() {
        val original = entry()
        val attempts = AtomicInteger()
        val initialCalls = model.calls.get()
        val operations = object : IdentificationActivities by activities {
            override fun identify(command: IdentificationCommand): IdentificationOutcome {
                if (command.entryId == original.entryId && attempts.incrementAndGet() == 1) {
                    // Supply a synthetic model decision. Lose the response after the real transaction commits.
                    val snapshot = assertNotNull(repository.begin(command, 1, Instant.now().plusSeconds(60)))
                    check(repository.accept(snapshot, selection(), metadata()) == IdentificationOutcome.IDENTIFIED)
                    throw ApplicationFailure.newFailure("Synthetic lost acknowledgement", "LostAck")
                }
                return activities.identify(command)
            }
        }
        TestWorkflowEnvironment.newInstance().use { environment ->
            val worker = environment.newWorker("identification")
            worker.registerWorkflowImplementationTypes(IdentificationWorkflowImpl::class.java)
            worker.registerActivitiesImplementations(operations)
            environment.start()
            val workflow = environment.workflowClient.newWorkflowStub(
                IdentificationWorkflow::class.java,
                WorkflowOptions.newBuilder().setTaskQueue("identification").build(),
            )
            // The other two entries have the same hash. Both must reuse the original, never each other.
            val result = workflow.identify(IdentificationBatch(original.scope, policy.copy(concurrency = 1)))
            assertThat(attempts.get()).isEqualTo(2)
            assertThat(model.calls.get()).isEqualTo(initialCalls)
            assertThat(result).isEqualTo(SyncResult(identified = 3))
            assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM entry_identification WHERE reused")).isEqualTo(2)
            assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM identification_observation")).isZero()
        }
    }

    @Test
    fun `same owner reuse records provenance without copying the file resolution`() {
        val command = entry()
        val deadline = Instant.now().plusSeconds(60)
        jdbc.update("UPDATE inventory_entry SET hash = ?", "0123456789abcdef0123456789abcdef01234567")
        val original = assertNotNull(repository.begin(command, 1, deadline))
        repository.accept(original, selection(), metadata())
        val copy = command.copy(entryId = queries.select(command.scope, null, 1).single())
        val target = assertNotNull(repository.begin(copy, 1, deadline))
        assertThat(repository.tryReuse(target)).isEqualTo(IdentificationOutcome.IDENTIFIED)
        val rows = jdbc.queryForList(
            "SELECT media_id, model, video_resolution, reused FROM entry_identification ORDER BY reused",
        )
        assertThat(rows.map { it["media_id"] }.distinct()).hasSize(1)
        assertThat(rows.map { it["model"] }).containsOnly(policy.model)
        assertThat(rows.map { it["reused"] }).containsExactly(false, true)
        assertThat(rows.map { it["video_resolution"] }).containsExactly("1080p", null)
    }

    @Test
    fun `reuse needs a visible original decision owned by this user`() {
        val command = entry()
        val hash = "0123456789abcdef0123456789abcdef01234567"
        jdbc.update("UPDATE inventory_entry SET hash = ? WHERE id = ?", hash, command.entryId)
        val snapshot = assertNotNull(repository.begin(command, 1, Instant.now().plusSeconds(60)))
        repository.accept(snapshot, selection(), metadata())
        val owner = command.scope.request.userId
        val version = policy.identificationVersion
        val match = assertNotNull(queries.findAcceptedByHash(owner, hash.uppercase(), version))
        assertThat(match.model).isEqualTo(policy.model)
        assertThat(match.promptVersion).isEqualTo(policy.promptVersion)
        assertThat(queries.findAcceptedByHash(UUID.randomUUID(), hash, version)).isNull()
        assertThat(queries.findAcceptedByHash(owner, hash, version + 1)).isNull()
        jdbc.update("UPDATE entry_identification SET reused = true WHERE entry_id = ?", command.entryId)
        assertThat(queries.findAcceptedByHash(owner, hash, version)).isNull()
        jdbc.update("UPDATE entry_identification SET reused = false WHERE entry_id = ?", command.entryId)
        jdbc.update("UPDATE inventory_sync SET completed_epoch = completed_epoch + 1")
        assertThat(queries.findAcceptedByHash(owner, hash, version)).isNull()
    }

    @Test
    fun `identification cannot target a retained copy absent from the published scan`() {
        val command = entry()
        val next = ScanScope(command.scope.request, inventory.allocateEpoch())
        inventory.initialize(next)
        assertThat(queries.select(next, null, 100)).isEmpty()
        provider.torrentStatus = 204
        scanner.scan(next, 1, Instant.now().plusSeconds(60)) {}
        assertThat(queries.select(next, null, 100)).isEmpty()
        assertThat(repository.begin(command.copy(scope = next), 1, Instant.now().plusSeconds(60))).isNull()
    }

    @Test
    fun `successful acceptance is atomic immutable and incremental`() {
        val command = entry()
        val snapshot = assertNotNull(repository.begin(command, 1, Instant.now().plusSeconds(60)))
        assertThat(repository.accept(snapshot, selection(), metadata())).isEqualTo(IdentificationOutcome.IDENTIFIED)
        assertThat(repository.accept(snapshot, selection(), metadata())).isEqualTo(IdentificationOutcome.SKIPPED)
        assertThat(repository.begin(command, 2, Instant.now().plusSeconds(60))).isNull()
        assertThat(repository.completedOutcome(command)).isEqualTo(IdentificationOutcome.IDENTIFIED)
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM identification_observation")).isZero()
        assertFailsWith<DataIntegrityViolationException> {
            jdbc.update(
                "INSERT INTO entry_identification SELECT * FROM entry_identification WHERE entry_id = ?",
                command.entryId,
            )
        }
        assertFailsWith<DataIntegrityViolationException> {
            jdbc.update(
                "UPDATE entry_identification SET media_id = NULL",
            )
        }
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM entry_identification")).isEqualTo(1)
        assertThat(queries.select(command.scope, null, 100).size).isEqualTo(2)
        val visible = library.list(localUserId(), LibraryFilter(), null, 48).items
        assertThat(visible.single().backdropUrl).isEqualTo(URI.create("https://artwork.invalid/backdrop"))
        assertThat(visible.map { it.title }).isEqualTo(listOf("Synthetic title"))
        assertThat(library.list(UUID.randomUUID(), LibraryFilter(), null, 48).items).isEmpty()
        val mediaId = assertNotNull(visible.single().id)
        assertThat(library.listCopies(localUserId(), mediaId, null, 100).items).hasSize(1)
        assertThat(library.listCopies(UUID.randomUUID(), mediaId, null, 100).items).isEmpty()
        val browser = Browser().apply { login() }
        val path = "/api/library/movies/${visible.single().id}/copies"
        val firstPage = browser.request(get(path).param("limit", "1"), csrf = false)
        assertThat(firstPage).hasStatusOk()
        assertThat(json.readTree(firstPage.response.contentAsString)["nextCursor"].isNull).isTrue()
        assertThat(browser.request(get(path).param("cursor", "not-valid"), csrf = false)).hasStatus(400)
        assertThat(browser.request(get(path).param("limit", "101"), csrf = false)).hasStatus(400)
        val mediaResponse = browser.request(get("/api/library/movies"), csrf = false)
        assertThat(mediaResponse).hasStatusOk()
        val publicMedia = json.readTree(mediaResponse.response.contentAsString)["items"].single()
        assertThat(publicMedia["backdropUrl"].asString()).isEqualTo("https://artwork.invalid/backdrop")
        assertThat(publicMedia.has("artworkUrl")).isFalse()
        assertThat(
            library.list(localUserId(), LibraryFilter(sort = LibrarySort.TITLE, search = "%"), null, 48).items,
        ).isEmpty()
    }

    @Test
    fun `newer attempt expiry source changes and new scan epoch fence stale acceptance`() {
        val command = entry()
        val old = assertNotNull(repository.begin(command, 1, Instant.now().plusSeconds(60)))
        val fresh = assertNotNull(repository.begin(command, 2, Instant.now().plusSeconds(60)))
        assertFailsWith<IdentificationWriteRejectedException> { repository.accept(old, selection(), metadata()) }
        assertFailsWith<IdentificationWriteRejectedException> {
            repository.begin(
                command,
                1,
                Instant.now().plusSeconds(60),
            )
        }
        jdbc.update("UPDATE inventory_entry SET name = 'changed' WHERE id = ?", command.entryId)
        assertFailsWith<IdentificationWriteRejectedException> { repository.accept(fresh, selection(), metadata()) }
        val replacement = assertNotNull(repository.begin(command, 3, Instant.now().plusSeconds(60)))
        jdbc.update("UPDATE identification_lease SET deadline = CURRENT_TIMESTAMP - INTERVAL '1 second'")
        assertFailsWith<IdentificationWriteRejectedException> {
            repository.accept(
                replacement,
                selection(),
                metadata(),
            )
        }
        val last = assertNotNull(repository.begin(command, 4, Instant.now().plusSeconds(60)))
        val next = ScanScope(command.scope.request, inventory.allocateEpoch())
        inventory.initialize(next)
        assertFailsWith<IdentificationWriteRejectedException> { repository.accept(last, selection(), metadata()) }
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM entry_identification")).isEqualTo(0)
    }

    @Test
    fun `deleted entry cannot be accepted and another user cannot identify it`() {
        val command = entry()
        val snapshot = assertNotNull(repository.begin(command, 1, Instant.now().plusSeconds(60)))
        val foreignScope =
            command.scope.copy(
                request =
                command.scope.request
                    .copy(userId = UUID.randomUUID()),
            )
        assertFailsWith<IdentificationWriteRejectedException> {
            repository.begin(command.copy(scope = foreignScope), 1, Instant.now().plusSeconds(60))
        }
        jdbc.update("DELETE FROM inventory_entry WHERE id = ?", command.entryId)
        assertThat(repository.accept(snapshot, selection(), metadata())).isEqualTo(IdentificationOutcome.SKIPPED)
    }

    @Test
    fun `observations track attempts while the lease controls which result can be published`() {
        val command = entry()

        fun status() = observationStatus(command.entryId)
        assertThat(status()).isNull()
        val first = assertNotNull(repository.begin(command, 1, Instant.now().plusSeconds(60)))
        assertThat(status()?.first).isEqualTo("IN_PROGRESS")
        assertFailsWith<DataIntegrityViolationException> {
            jdbc.update("UPDATE identification_observation SET status = 'FAILED', reason = NULL")
        }
        jdbc.update("UPDATE identification_lease SET deadline = CURRENT_TIMESTAMP - INTERVAL '1 second'")
        assertThat(status()?.first).isEqualTo("IN_PROGRESS")
        val fresh = assertNotNull(repository.begin(command, 2, Instant.now().plusSeconds(60)))
        val decision = Identification.Unresolved(
            UnresolvedReason.UNSUPPORTED_CONTENT,
            "The entry describes unsupported TV content",
        )
        assertFailsWith<IdentificationWriteRejectedException> { repository.unresolved(first, decision) }
        assertThat(repository.unresolved(fresh, decision))
            .isEqualTo(IdentificationOutcome.UNRESOLVED)
        assertThat(status()?.first).isEqualTo("UNRESOLVED")
        assertThat(status()?.second).contains("unsupported TV")
        assertThat(repository.begin(command, 3, Instant.now().plusSeconds(60))).isNull()
        assertThat(repository.completedOutcome(command)).isEqualTo(IdentificationOutcome.UNRESOLVED)
        assertThat(repository.recordFailure(command)).isEqualTo(IdentificationOutcome.UNRESOLVED)

        val nextScope = ScanScope(command.scope.request, inventory.allocateEpoch())
        inventory.initialize(nextScope)
        scanner.scan(nextScope, 1, Instant.now().plusSeconds(60)) {}
        inventory.close(nextScope)
        val unchanged = command.copy(scope = nextScope)
        assertThat(queries.select(nextScope, null, 100)).doesNotContain(command.entryId)
        assertThat(repository.begin(unchanged, 1, Instant.now().plusSeconds(60))).isNull()
        assertThat(repository.completedOutcome(unchanged)).isEqualTo(IdentificationOutcome.SKIPPED)
        val next = unchanged.copy(policy = policy.copy(identificationVersion = policy.identificationVersion + 1))
        assertThat(queries.select(nextScope, null, 100, next.policy.identificationVersion)).contains(command.entryId)
        val running = assertNotNull(repository.begin(next, 1, Instant.now().plusSeconds(60)))
        assertThat(repository.recordFailure(next)).isEqualTo(IdentificationOutcome.FAILED)
        assertThat(status()?.first).isEqualTo("FAILED")
        assertThat(queries.select(nextScope, null, 100, next.policy.identificationVersion)).contains(command.entryId)
        assertThat(status()?.second).contains("exhausted or rejected")
        assertFailsWith<IdentificationWriteRejectedException> { repository.accept(running, selection(), metadata()) }
        assertFailsWith<IdentificationWriteRejectedException> { repository.recordFailure(command) }
        assertThat(status()?.first).isEqualTo("FAILED")
    }

    @Test
    fun `reauthorization rejects the old worker without rewriting its observation`() {
        val command = entry()
        repository.begin(command, 1, Instant.now().plusSeconds(60))
        Browser().login()
        assertThat(observationStatus(command.entryId)?.first).isEqualTo("IN_PROGRESS")
        assertFailsWith<IdentificationWriteRejectedException> { repository.recordFailure(command) }
    }

    private fun observationStatus(entryId: UUID): Pair<String, String?>? = jdbc
        .query(
            "SELECT status, reason FROM identification_observation WHERE entry_id = ?",
            { row, _ -> row.getString("status") to row.getString("reason") },
            entryId,
        ).singleOrNull()

    @Test
    fun `different entries can be claimed while the first claim is uncommitted`() {
        val command = entry()
        val other = command.copy(entryId = queries.select(command.scope, command.entryId, 1).single())
        val deadline = Instant.now().plusSeconds(60)
        Executors.newSingleThreadExecutor().use { executor ->
            transactions.executeWithoutResult {
                assertNotNull(repository.begin(command, 1, deadline))
                val claimed = executor.submit<Boolean> {
                    transactions.execute {
                        jdbc.execute("SET LOCAL lock_timeout = '1s'")
                        repository.begin(other, 1, deadline) != null
                    }
                }
                assertThat(claimed.get(5, TimeUnit.SECONDS)).isTrue()
            }
        }
    }

    @Test
    fun `expiry during publication rolls back the movie and identification together`() {
        val command = entry()
        val snapshot = assertNotNull(repository.begin(command, 1, Instant.now().plusSeconds(60)))
        assertFailsWith<IdentificationWriteRejectedException> {
            transactions.executeWithoutResult {
                // Force expiry between the initial check and lease consumption without a timing race.
                // Rolling back the transaction removes both the function and trigger.
                jdbc.execute(
                    """
                    CREATE FUNCTION pg_temp.expire_claim() RETURNS trigger LANGUAGE plpgsql AS $$
                    BEGIN
                        UPDATE identification_lease SET deadline = clock_timestamp() WHERE entry_id = NEW.entry_id;
                        RETURN NEW;
                    END;
                    $$;
                    CREATE TRIGGER expire_claim AFTER INSERT ON entry_identification
                    FOR EACH ROW EXECUTE FUNCTION pg_temp.expire_claim()
                    """.trimIndent(),
                )
                repository.accept(snapshot, selection(), metadata())
            }
        }
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM entry_identification")).isZero()
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM media")).isZero()
        assertThat(repository.accept(snapshot, selection(), metadata())).isEqualTo(IdentificationOutcome.IDENTIFIED)
    }

    private fun entry(): IdentificationCommand {
        Browser().login()
        val request =
            inventory.request(
                localUserId(),
                connectionId(),
                scanPolicy,
            )
        val scope = ScanScope(request, inventory.allocateEpoch())
        inventory.initialize(scope)
        scanner.scan(scope, 1, Instant.now().plusSeconds(60)) {}
        inventory.close(scope)
        return IdentificationCommand(scope, queries.select(scope, null, 100).first(), policy)
    }

    private fun selection() = Identification.Identified(17, "Synthetic test evidence", VideoResolution.FULL_HD)

    private fun metadata(version: Int = policy.metadataVersion, art: String? = "https://artwork.invalid/backdrop") =
        MovieContribution(
            MetadataSource.TMDB,
            listOf(ExternalMovieId.Tmdb(17), ExternalMovieId.Imdb("tt0000017")),
            MovieMetadata(title = "Synthetic title", year = 2025, backdropUrl = art),
            schemaVersion = version,
        )

    @Autowired lateinit var catalog: MovieCatalog

    @Test
    fun `only an exact current complete TMDB snapshot can satisfy a fresh model decision`() {
        val command = entry()
        val snapshot = assertNotNull(repository.begin(command, 1, Instant.now().plusSeconds(60)))
        assertThat(repository.acceptIfCurrent(snapshot, selection())).isNull()
        val id = catalog.contribute(metadata(art = null))
        assertThat(repository.acceptIfCurrent(snapshot, selection())).isNull()
        catalog.contribute(metadata())
        assertThat(repository.acceptIfCurrent(snapshot, selection().copy(tmdbId = 18))).isNull()
        transactions.executeWithoutResult {
            assertThat(catalog.currentTmdbMovie(ExternalMovieId.Tmdb(17), policy.metadataVersion + 1)).isNull()
        }
        assertThat(repository.acceptIfCurrent(snapshot, selection())).isEqualTo(IdentificationOutcome.IDENTIFIED)
        assertThat(
            jdbc.queryForObject<UUID>("SELECT media_id FROM entry_identification WHERE NOT reused"),
        ).isEqualTo(id)
        assertThat(repository.acceptIfCurrent(snapshot, selection())).isEqualTo(IdentificationOutcome.SKIPPED)
    }
}
