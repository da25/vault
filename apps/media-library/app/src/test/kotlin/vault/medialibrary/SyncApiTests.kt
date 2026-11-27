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
import vault.medialibrary.identification.IdentificationSummary
import vault.medialibrary.sync.ConnectionScanWorkflowImpl
import vault.medialibrary.sync.IdentificationActivities
import vault.medialibrary.sync.IdentificationOperations
import vault.medialibrary.sync.IdentificationWorkflowImpl
import vault.medialibrary.sync.InventoryActivities
import vault.medialibrary.sync.SyncWorkflowImpl
import vault.medialibrary.sync.syncWorkflowId
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@Timeout(60)
internal class SyncApiTests : ApplicationIntegrationTest() {
    @Autowired lateinit var temporal: TestWorkflowEnvironment

    @Autowired lateinit var identificationActivities: IdentificationActivities

    @Autowired lateinit var activities: InventoryActivities
    private lateinit var workers: WorkerFactory
    private val rejectOne = AtomicBoolean(false)

    @BeforeEach
    fun startWorkers() {
        workers = WorkerFactory.newInstance(temporal.workflowClient)
        val worker = workers.newWorker("inventory")
        worker.registerWorkflowImplementationTypes(
            SyncWorkflowImpl::class.java,
            ConnectionScanWorkflowImpl::class.java,
            IdentificationWorkflowImpl::class.java,
        )
        worker.registerActivitiesImplementations(
            activities,
            object : IdentificationOperations by identificationActivities {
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
    fun `one user can sync two selected accounts through the native parent and child workflows`() {
        val browser = Browser()
        browser.login(42)
        assertThat(browser.connect(84)).hasStatus(200)
        val accepted = start(browser, listOf(connectionId(42), connectionId(84)))
        assertThat(accepted).withFailMessage(accepted.response.contentAsString).hasStatus(202)
        finish(localUserId(), runId(accepted))
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM debrid_entry")).isEqualTo(6)
        assertThat(
            jdbc.queryForObject<Int>("SELECT count(*) FROM debrid_connection WHERE scan_completed AND NOT scan_open"),
        ).isEqualTo(2)
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM app_user")).isEqualTo(1)
    }

    @Test
    fun `start captures owned selection returns native status and completes against the synthetic provider`() {
        val browser = Browser()
        browser.login()
        val result = start(browser, listOf(connectionId()))
        assertThat(result).withFailMessage(result.response.contentAsString).hasStatus(202)
        val body = json.readTree(result.response.contentAsString)
        assertThat(body.has("status")).isFalse()
        val runId = body["runId"].asString()
        finish(localUserId(), runId)
        val status = browser.request(get("/api/sync/current").param("runId", runId))
        assertThat(status).withFailMessage(status.response.contentAsString).hasStatus(200)
        assertThat(
            json.readTree(status.response.contentAsString)["status"].asString(),
        ).isEqualTo("COMPLETED")
        assertThat(json.readTree(status.response.contentAsString)["result"])
            .isEqualTo(json.readTree("""{"identified":0,"unresolved":3,"failed":0,"skipped":0,"removed":0}"""))
        val observations = jdbc.queryForList("SELECT status, reason FROM identification_observation")
        assertThat(observations.map { it["status"] }).containsOnly("UNRESOLVED")
        assertThat(observations.map { it["reason"] as String? }).allSatisfy { assertThat(it).isNotBlank() }
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM debrid_entry")).isEqualTo(3)
        for (privateValue in listOf(
            "generation",
            "authorizationGeneration",
            "accessToken",
            "refreshToken",
            "filename",
            "clientSecret",
        )) {
            assertThat(
                status.response.contentAsString
                    .contains(privateValue),
            ).isFalse()
        }
    }

    @Test
    fun `a completed sync reports exhausted failures and persists a safe private entry outcome`() {
        val browser = Browser()
        browser.login()
        rejectOne.set(true)
        val accepted = start(browser, listOf(connectionId()))
        val id = runId(accepted)
        finish(localUserId(), id)
        val status = browser.request(get("/api/sync/current").param("runId", id))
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
    fun `a pending sync accepts once conflicts within its user and status does not require a worker`() {
        val browser = Browser()
        browser.login()
        val id = connectionId()
        val userId = localUserId()
        stopWorkers()
        var runId: String? = null
        try {
            val accepted = start(browser, listOf(id))
            assertThat(accepted).withFailMessage(accepted.response.contentAsString).hasStatus(202)
            runId = json.readTree(accepted.response.contentAsString)["runId"].asString()
            val conflict = start(browser, listOf(id))
            assertThat(conflict).withFailMessage(conflict.response.contentAsString).hasStatus(409)
            assertThat(
                json.readTree(conflict.response.contentAsString)["type"].asString(),
            ).isEqualTo("urn:media-library:sync-active")
            val status = browser.request(get("/api/sync/current"))
            assertThat(status).hasStatus(200)
            assertThat(json.readTree(status.response.contentAsString)["runId"].asString()).isEqualTo(runId)
            assertThat(provider.torrentCalls.get()).isEqualTo(0)
        } finally {
            startWorkers()
            runId?.let { finish(userId, it) }
        }
    }

    @Test
    fun `unknown and foreign selections fail atomically before starting any workflow`() {
        val owner = Browser()
        owner.login(42)
        val userId = localUserId()
        val ownedId = connectionId(42)
        val other = Browser()
        other.login(84)
        val foreignId = connectionId(84)
        for (ids in listOf(listOf(UUID.randomUUID()), listOf(foreignId), listOf(ownedId, foreignId))) {
            val response = start(owner, ids)
            assertThat(response).withFailMessage(response.response.contentAsString).hasStatus(404)
        }
        assertThat(owner.request(get("/api/sync/current"))).hasStatus(404)
        assertThat(other.request(get("/api/sync/current"))).hasStatus(404)
        assertThat(provider.torrentCalls.get()).isEqualTo(0)
        val epoch =
            jdbc.queryForObject<Long>(
                "SELECT d.scan_epoch FROM debrid_connection d JOIN service_connection c ON c.id = d.id WHERE c.user_id = ?",
                userId,
            )
        assertThat(epoch).isEqualTo(0L)
    }

    @Test
    fun `authentication CSRF and request validation use the existing Spring boundary`() {
        assertThat(mvc.perform(get("/api/sync/current"))).hasStatus(401)
        val anonymous = Browser()
        anonymous.csrf()
        assertThat(anonymous.request(syncPost("{\"connectionIds\":[]}"))).hasStatus(401)
        val browser = Browser()
        browser.login()
        val validBody = json.writeValueAsString(mapOf("connectionIds" to listOf(connectionId())))
        assertThat(browser.request(syncPost(validBody), csrf = false)).hasStatus(403)
        browser.csrf()
        val invalidBodies =
            listOf(
                "{\"connectionIds\":[]}",
                "{\"connectionIds\":[null]}",
                "{\"connectionIds\":[\"bad-id\"]}",
            )
        for (body in invalidBodies) {
            assertThat(browser.request(syncPost(body))).withFailMessage(body).hasStatus(400)
        }
        assertThat(browser.request(get("/api/sync/current").param("runId", "bad-id"))).hasStatus(400)
        assertThat(provider.torrentCalls.get()).isEqualTo(0)
    }

    @Test
    fun `run targeting is private and keeps the old run inspectable after an intentional new sync`() {
        val first = Browser()
        first.login(42)
        val firstUser = localUserId()
        val firstRun = runId(start(first, listOf(connectionId(42))))
        finish(firstUser, firstRun)
        val secondRun = runId(start(first, listOf(connectionId(42))))
        finish(firstUser, secondRun)
        assertThat(secondRun).isNotEqualTo(firstRun)
        val old = first.request(get("/api/sync/current").param("runId", firstRun))
        assertThat(old).hasStatus(200)
        assertThat(json.readTree(old.response.contentAsString)["runId"].asString()).isEqualTo(firstRun)
        assertThat(runId(first.request(get("/api/sync/current")))).isEqualTo(secondRun)
        val other = Browser()
        other.login(84)
        assertThat(other.request(get("/api/sync/current").param("runId", firstRun))).hasStatus(404)
        val otherUser =
            jdbc.queryForObject<UUID>(
                "SELECT user_id FROM service_connection WHERE external_account_id = '84'",
            )!!
        val otherRun = runId(start(other, listOf(connectionId(84))))
        finish(otherUser, otherRun)
        assertThat(first.request(get("/api/sync/current").param("runId", otherRun))).hasStatus(404)
    }

    @Test
    fun `auto sync respects cooldown while manual bodyless sync bypasses it and reports removed entries`() {
        val browser = Browser()
        browser.signIn("google-auto")
        browser.csrf()
        // No connections yet -> 204 No Content.
        assertThat(browser.request(post("/api/sync/auto"))).hasStatus(204)

        browser.connect(42)
        val userId = localUserId()
        browser.csrf()
        val autoStarted = browser.request(post("/api/sync/auto"))
        assertThat(autoStarted).hasStatus(202)
        val firstRun = runId(autoStarted)
        finish(userId, firstRun)

        // Immediately calling auto-sync again within cooldown -> 204 No Content.
        assertThat(browser.request(post("/api/sync/auto"))).hasStatus(204)

        // Insert a stale entry absent from the provider and trigger manual bodyless sync -> bypasses cooldown & reports removed=1.
        jdbc.update(
            """
            INSERT INTO debrid_entry (id, connection_id, source_id, name, hash, size_bytes, status, added_at)
            VALUES (
                uuidv7(),
                ?,
                'stale-entry-1',
                'Removed.Movie.2020.mkv',
                '0123456789012345678901234567890123456799',
                12345,
                'downloaded',
                CURRENT_TIMESTAMP
            )
            """.trimIndent(),
            connectionId(42),
        )
        val manual = browser.request(post("/api/sync"))
        assertThat(manual).hasStatus(202)
        val secondRun = runId(manual)
        finish(userId, secondRun)

        val status = json.readTree(
            browser.request(get("/api/sync/current").param("runId", secondRun)).response.contentAsString,
        )
        assertThat(status["status"].asString()).isEqualTo("COMPLETED")
        assertThat(status["result"]["removed"].asLong()).isEqualTo(1L)
    }

    @Test
    fun `hard-terminated sync workflow reports TERMINATED and recovers cleanly on the next sync`() {
        val browser = Browser()
        browser.login()
        val userId = localUserId()
        stopWorkers()
        val terminatedRun = runId(start(browser, listOf(connectionId())))
        temporal.workflowClient
            .newUntypedWorkflowStub(
                WorkflowTargetOptions
                    .newBuilder()
                    .setWorkflowId(syncWorkflowId(userId))
                    .setRunId(terminatedRun)
                    .build(),
            ).terminate("simulated hard crash")

        val terminatedStatus = browser.request(get("/api/sync/current").param("runId", terminatedRun))
        assertThat(terminatedStatus).hasStatusOk()
        assertThat(json.readTree(terminatedStatus.response.contentAsString)["status"].asString())
            .isEqualTo("TERMINATED")

        startWorkers()
        val recoveredRun = runId(start(browser, listOf(connectionId())))
        assertThat(recoveredRun).isNotEqualTo(terminatedRun)
        finish(userId, recoveredRun)

        val recoveredStatus = browser.request(get("/api/sync/current").param("runId", recoveredRun))
        assertThat(recoveredStatus).hasStatusOk()
        assertThat(json.readTree(recoveredStatus.response.contentAsString)["status"].asString())
            .isEqualTo("COMPLETED")
    }

    private fun runId(result: MvcTestResult): String =
        json.readTree(result.response.contentAsString)["runId"].asString()

    private fun syncPost(body: String) = post("/api/sync").contentType(MediaType.APPLICATION_JSON).content(body)

    private fun start(browser: Browser, ids: List<UUID>) = run {
        browser.csrf()
        browser.request(syncPost(json.writeValueAsString(mapOf("connectionIds" to ids))))
    }

    private fun finish(userId: UUID, runId: String) {
        temporal.workflowClient
            .newUntypedWorkflowStub(
                WorkflowTargetOptions
                    .newBuilder()
                    .setWorkflowId(syncWorkflowId(userId))
                    .setRunId(runId)
                    .build(),
            ).getResult(20, TimeUnit.SECONDS, IdentificationSummary::class.java)
    }
}
