package vault.medialibrary

import io.temporal.client.WorkflowTargetOptions
import io.temporal.failure.ApplicationFailure
import io.temporal.testing.TestWorkflowEnvironment
import io.temporal.worker.WorkerFactory
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.jdbc.core.queryForObject
import org.springframework.test.web.servlet.assertj.MvcTestResult
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import vault.medialibrary.identification.IdentificationCommand
import vault.medialibrary.identification.IdentificationOutcome
import vault.medialibrary.inventory.persistence.InventoryCleanup
import vault.medialibrary.sync.SyncResult
import vault.medialibrary.sync.activities.IdentificationActivities
import vault.medialibrary.sync.activities.InventoryActivities
import vault.medialibrary.sync.workflows.ConnectionScanWorkflowImpl
import vault.medialibrary.sync.workflows.ConnectionSyncWorkflowImpl
import vault.medialibrary.sync.workflows.IdentificationWorkflowImpl
import vault.medialibrary.sync.workflows.connectionSyncWorkflowId
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@Timeout(60)
internal class SyncApiTests : ApplicationIntegrationTest() {
    @Autowired lateinit var temporal: TestWorkflowEnvironment

    @Autowired lateinit var identificationActivities: IdentificationActivities

    @Autowired lateinit var activities: InventoryActivities

    @Autowired lateinit var cleanup: InventoryCleanup
    private lateinit var workers: WorkerFactory
    private val rejectOne = AtomicBoolean(false)

    @BeforeEach
    fun startWorkers() {
        workers = WorkerFactory.newInstance(temporal.workflowClient)
        val connectorWorker = workers.newWorker("connector-real-debrid")
        connectorWorker.registerWorkflowImplementationTypes(
            ConnectionSyncWorkflowImpl::class.java,
            ConnectionScanWorkflowImpl::class.java,
        )
        connectorWorker.registerActivitiesImplementations(activities)

        val identificationWorker = workers.newWorker("identification")
        identificationWorker.registerWorkflowImplementationTypes(IdentificationWorkflowImpl::class.java)
        identificationWorker.registerActivitiesImplementations(
            object : IdentificationActivities by identificationActivities {
                override fun identify(command: IdentificationCommand): IdentificationOutcome {
                    if (rejectOne.compareAndSet(true, false)) {
                        throw ApplicationFailure.newNonRetryableFailure(
                            "PRIVATE_SYNTHETIC_FAILURE_BODY",
                            "SyntheticRejected",
                        )
                    }
                    return identificationActivities.identify(command)
                }
            },
        )
        workers.start()
    }

    @AfterEach
    fun stopWorkers() {
        workers.shutdownNow()
        workers.awaitTermination(10, TimeUnit.SECONDS)
    }

    @Test
    fun `one user can sync multiple selected accounts in parallel through independent per-connection workflows`() {
        val browser = Browser()
        browser.login(42)
        assertThat(browser.connect(84)).hasStatus(200)
        val ids = listOf(connectionId(42), connectionId(84))
        val accepted = start(browser, ids)
        assertThat(accepted).withFailMessage(accepted.response.contentAsString).hasStatus(202)
        val items = syncItems(accepted)
        assertThat(items).hasSize(2)
        for ((connId, runId) in items) {
            finish(localUserId(), connId, runId)
        }
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM inventory_entry")).isEqualTo(6)
        assertThat(
            jdbc.queryForObject<Int>(
                "SELECT count(*) FROM inventory_sync WHERE scan_completed AND NOT scan_open AND last_synced_at IS NOT NULL AND completed_epoch > 0",
            ),
        ).isEqualTo(2)
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM app_user")).isEqualTo(1)
    }

    @Test
    fun `a blocked account does not prevent the healthy account from syncing`() {
        val browser = Browser()
        browser.login(42)
        assertThat(browser.connect(84)).hasStatus(200)
        val blocked = connectionId(42)
        val healthy = connectionId(84)
        jdbc.update("UPDATE linked_account SET reauthorization_required = true WHERE id = ?", blocked)
        val response = start(browser, listOf(blocked, healthy))
        assertThat(response).hasStatus(202)
        val failure = json.readTree(response.response.contentAsString)["failures"].single()
        assertThat(failure["connectionId"].asString()).isEqualTo(blocked.toString())
        assertThat(failure["reason"].asString()).isEqualTo("REAUTHORIZATION_REQUIRED")
        val (account, run) = syncItems(response).single()
        assertThat(account).isEqualTo(healthy)
        finish(localUserId(), healthy, run)
        assertThat(browser.request(get("/api/syncs/$run?connectionId=$blocked"))).hasStatus(404)
    }

    @Test
    fun `start captures owned accounts returns sync items and completes against the synthetic provider`() {
        val browser = Browser()
        browser.login()
        val connId = connectionId()
        val result = start(browser, listOf(connId))
        assertThat(result).withFailMessage(result.response.contentAsString).hasStatus(202)
        val body = json.readTree(result.response.contentAsString)["items"].single()
        assertThat(body["status"].asString()).isEqualTo("RUNNING")
        assertThat(body["connectionId"].asString()).isEqualTo(connId.toString())
        val runId = body["id"].asString()
        finish(localUserId(), connId, runId)
        val status = browser.request(get("/api/syncs/$runId?connectionId=$connId"))
        assertThat(status).withFailMessage(status.response.contentAsString).hasStatus(200)
        val statusBody = json.readTree(status.response.contentAsString)
        assertThat(statusBody["status"].asString()).isEqualTo("COMPLETED")
        assertThat(statusBody["connectionId"].asString()).isEqualTo(connId.toString())
        assertThat(statusBody["result"])
            .isEqualTo(json.readTree("""{"identified":0,"unresolved":3,"failed":0,"skipped":0,"removed":0}"""))
        val observations = jdbc.queryForList("SELECT status, reason FROM identification_observation")
        assertThat(observations.map { it["status"] }).containsOnly("UNRESOLVED")
        assertThat(observations.map { it["reason"] as String? }).allSatisfy { assertThat(it).isNotBlank() }
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM inventory_entry")).isEqualTo(3)
        for (privateValue in listOf(
            "generation",
            "authorizationGeneration",
            "accessToken",
            "refreshToken",
            "filename",
            "clientSecret",
        )) {
            assertThat(status.response.contentAsString.contains(privateValue)).isFalse()
        }
    }

    @Test
    fun `a completed sync reports exhausted failures and persists a safe private entry outcome`() {
        val browser = Browser()
        browser.login()
        val connId = connectionId()
        rejectOne.set(true)
        val accepted = start(browser, listOf(connId))
        val id = syncId(accepted)
        finish(localUserId(), connId, id)
        val status = browser.request(get("/api/syncs/$id?connectionId=$connId"))
        assertThat(status).hasStatusOk()
        val result = json.readTree(status.response.contentAsString)
        assertThat(result["status"].asString()).isEqualTo("COMPLETED")
        assertThat(
            result["result"],
        ).isEqualTo(json.readTree("""{"identified":0,"unresolved":2,"failed":1,"skipped":0,"removed":0}"""))
        val observations = jdbc.queryForList("SELECT status, reason FROM identification_observation")
        val failed = observations.single { it["status"] == "FAILED" }
        assertThat(failed["reason"] as String).contains("exhausted or rejected")
        assertThat(failed["reason"] as String).doesNotContain("PRIVATE_SYNTHETIC_FAILURE_BODY")
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM identification_lease")).isZero()
    }

    @Test
    fun `a pending sync coalesces duplicate starts via signal-with-start and status does not require a worker`() {
        val browser = Browser()
        browser.login()
        val connId = connectionId()
        val userId = localUserId()
        stopWorkers()
        var runId: String? = null
        try {
            val accepted = start(browser, listOf(connId))
            assertThat(accepted).withFailMessage(accepted.response.contentAsString).hasStatus(202)
            runId = syncId(accepted)
            // Replace the grant while the workflow is pending. The first pass must read it from the DB.
            jdbc.update(
                "UPDATE linked_account SET authorization_generation = ? WHERE id = ?",
                UUID.randomUUID(),
                connId,
            )
            val coalesced = start(browser, listOf(connId))
            assertThat(coalesced).withFailMessage(coalesced.response.contentAsString).hasStatus(202)
            assertThat(syncId(coalesced)).isEqualTo(runId)
            val status = browser.request(get("/api/syncs/$runId?connectionId=$connId"))
            assertThat(status).hasStatus(200)
            assertThat(json.readTree(status.response.contentAsString)["id"].asString()).isEqualTo(runId)
            assertThat(provider.torrentCalls.get()).isEqualTo(0)
        } finally {
            startWorkers()
            runId?.let { finish(userId, connId, it) }
        }
    }

    @Test
    fun `unknown foreign and reauthorization-required connections fail before starting any workflow`() {
        val owner = Browser()
        owner.login(42)
        val ownedId = connectionId(42)
        val other = Browser()
        other.login(84)
        val foreignId = connectionId(84)
        for (ids in listOf(listOf(UUID.randomUUID()), listOf(foreignId), listOf(ownedId, foreignId))) {
            assertThat(start(owner, ids)).hasStatus(404)
        }
        jdbc.update("UPDATE linked_account SET reauthorization_required = true WHERE id = ?", ownedId)
        val stale = start(owner, listOf(ownedId))
        assertThat(stale).hasStatus(202)
        assertThat(json.readTree(stale.response.contentAsString)["failures"].single()["reason"].asString())
            .isEqualTo("REAUTHORIZATION_REQUIRED")
        assertThat(provider.torrentCalls.get()).isEqualTo(0)
    }

    @Test
    fun `authentication CSRF and request validation use the existing Spring boundary`() {
        assertThat(mvc.perform(get("/api/syncs"))).hasStatus(401)
        val anonymous = Browser()
        anonymous.csrf()
        assertThat(anonymous.request(syncPost("""{"connectionIds":[]}"""))).hasStatus(401)
        val browser = Browser()
        browser.login()
        val validBody = json.writeValueAsString(mapOf("connectionIds" to listOf(connectionId())))
        val missingToken = browser.request(syncPost(validBody), csrf = false)
        assertThat(missingToken).hasStatus(403)
        assertThat(missingToken.mvcResult.response.getHeader("X-Vault-Csrf-Invalid")).isEqualTo("1")
        browser.csrf()
        for (body in listOf(
            """{"connectionIds":[]}""",
            """{"connectionIds":[null]}""",
            """{"connectionIds":["bad"]}""",
        )) {
            assertThat(browser.request(syncPost(body))).withFailMessage(body).hasStatus(400)
        }
        assertThat(browser.request(get("/api/syncs/bad-id"))).hasStatus(400)
        assertThat(provider.torrentCalls.get()).isEqualTo(0)
    }

    @Test
    fun `run targeting is private and keeps the old run inspectable after an intentional new sync`() {
        val first = Browser()
        first.login(42)
        val firstUser = localUserId()
        val firstConn = connectionId(42)
        val firstRun = syncId(start(first, listOf(firstConn)))
        finish(firstUser, firstConn, firstRun)
        val decisions = jdbc.queryForList(
            "SELECT entry_id, scan_epoch, unresolved_reason FROM identification_observation ORDER BY entry_id",
        )
        assertThat(decisions.map { it["unresolved_reason"] }).containsOnly("NO_MATCH")
        val secondRun = syncId(start(first, listOf(firstConn)))
        finish(firstUser, firstConn, secondRun)
        assertThat(secondRun).isNotEqualTo(firstRun)
        val latest = first.request(get("/api/syncs/$secondRun?connectionId=$firstConn"))
        assertThat(json.readTree(latest.response.contentAsString)["result"]["unresolved"].asInt()).isZero()
        assertThat(
            jdbc.queryForList(
                "SELECT entry_id, scan_epoch, unresolved_reason FROM identification_observation ORDER BY entry_id",
            ),
        ).isEqualTo(decisions)
        val old = first.request(get("/api/syncs/$firstRun?connectionId=$firstConn"))
        assertThat(old).hasStatus(200)
        assertThat(json.readTree(old.response.contentAsString)["id"].asString()).isEqualTo(firstRun)
        val other = Browser()
        other.login(84)
        assertThat(other.request(get("/api/syncs/$firstRun?connectionId=$firstConn"))).hasStatus(404)
        assertThat(other.request(post("/api/syncs/$firstRun/cancel?connectionId=$firstConn"))).hasStatus(404)
        val otherUser =
            jdbc.queryForObject<UUID>(
                "SELECT user_id FROM linked_account WHERE external_account_id = '84'",
            )!!
        val otherConn = connectionId(84)
        val otherRun = syncId(start(other, listOf(otherConn)))
        finish(otherUser, otherConn, otherRun)
        assertThat(first.request(get("/api/syncs/$otherRun?connectionId=$otherConn"))).hasStatus(404)
    }

    @Test
    fun `sync advances completed epoch hides stale entries atomically and daily GC purges them`() {
        val browser = Browser()
        browser.login(42)
        val userId = localUserId()
        val connId = connectionId(42)
        val firstRun = syncId(start(browser, listOf(connId)))
        finish(userId, connId, firstRun)

        jdbc.update(
            """
            INSERT INTO inventory_entry (id, account_id, source_id, name, hash, size_bytes, status, added_at, last_seen_epoch)
            VALUES (
                uuidv7(),
                ?,
                'stale-entry-1',
                'Removed.Movie.2020.mkv',
                '0123456789012345678901234567890123456799',
                12345,
                'downloaded',
                CURRENT_TIMESTAMP,
                (SELECT completed_epoch FROM inventory_sync WHERE account_id = ?)
            )
            """.trimIndent(),
            connId,
            connId,
        )
        val manual = start(browser, listOf(connId))
        assertThat(manual).hasStatus(202)
        val secondRun = syncId(manual)
        finish(userId, connId, secondRun)

        val status = json.readTree(
            browser.request(get("/api/syncs/$secondRun?connectionId=$connId")).response.contentAsString,
        )
        assertThat(status["status"].asString()).isEqualTo("COMPLETED")
        assertThat(status["result"]["removed"].asLong()).isEqualTo(1L)

        // Stale row still exists until GC sweeps it, and GC removes only the stale row.
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM inventory_entry")).isEqualTo(4)
        assertThat(cleanup.purgeStaleEntries(500)).isEqualTo(1)
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM inventory_entry")).isEqualTo(3)
    }

    @Test
    fun `hard-terminated sync workflow reports TERMINATED and recovers cleanly on the next sync`() {
        val browser = Browser()
        browser.login()
        val userId = localUserId()
        val connId = connectionId()
        stopWorkers()
        val terminatedRun = syncId(start(browser, listOf(connId)))
        temporal.workflowClient
            .newUntypedWorkflowStub(
                WorkflowTargetOptions
                    .newBuilder()
                    .setWorkflowId(connectionSyncWorkflowId(userId, connId))
                    .setRunId(terminatedRun)
                    .build(),
            ).terminate("simulated hard crash")

        val terminatedStatus = browser.request(get("/api/syncs/$terminatedRun?connectionId=$connId"))
        assertThat(terminatedStatus).hasStatusOk()
        assertThat(json.readTree(terminatedStatus.response.contentAsString)["status"].asString())
            .isEqualTo("TERMINATED")

        startWorkers()
        val recoveredRun = syncId(start(browser, listOf(connId)))
        assertThat(recoveredRun).isNotEqualTo(terminatedRun)
        finish(userId, connId, recoveredRun)

        val recoveredStatus = browser.request(get("/api/syncs/$recoveredRun?connectionId=$connId"))
        assertThat(recoveredStatus).hasStatusOk()
        assertThat(json.readTree(recoveredStatus.response.contentAsString)["status"].asString())
            .isEqualTo("COMPLETED")
    }

    private fun syncItems(result: MvcTestResult): List<Pair<UUID, String>> =
        json.readTree(result.response.contentAsString)["items"].toList().map { node ->
            UUID.fromString(node["connectionId"].asString()) to node["id"].asString()
        }

    private fun syncId(result: MvcTestResult): String =
        json.readTree(result.response.contentAsString)["items"].single()["id"].asString()

    private fun syncPost(body: String) = post("/api/syncs").contentType(MediaType.APPLICATION_JSON).content(body)

    private fun start(browser: Browser, ids: List<UUID>) = run {
        browser.csrf()
        browser.request(syncPost(json.writeValueAsString(mapOf("connectionIds" to ids))))
    }

    private fun finish(userId: UUID, connectionId: UUID, runId: String) {
        temporal.workflowClient
            .newUntypedWorkflowStub(
                WorkflowTargetOptions
                    .newBuilder()
                    .setWorkflowId(connectionSyncWorkflowId(userId, connectionId))
                    .setRunId(runId)
                    .build(),
            ).getResult(20, TimeUnit.SECONDS, SyncResult::class.java)
    }
}
