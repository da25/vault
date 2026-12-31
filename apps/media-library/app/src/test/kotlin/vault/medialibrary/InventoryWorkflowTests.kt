package vault.medialibrary

import io.temporal.activity.Activity
import io.temporal.client.WorkflowClient
import io.temporal.client.WorkflowFailedException
import io.temporal.client.WorkflowOptions
import io.temporal.client.WorkflowStub
import io.temporal.common.converter.DefaultDataConverter
import io.temporal.failure.ApplicationFailure
import io.temporal.failure.CanceledFailure
import io.temporal.testing.TestEnvironmentOptions
import io.temporal.testing.TestWorkflowEnvironment
import io.temporal.testing.WorkflowReplayer
import io.temporal.worker.WorkerFactory
import io.temporal.worker.WorkerFactoryOptions
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.queryForObject
import vault.medialibrary.identification.IdentificationCommand
import vault.medialibrary.identification.IdentificationPolicy
import vault.medialibrary.inventory.ScanPolicy
import vault.medialibrary.inventory.ScanRequest
import vault.medialibrary.inventory.ScanScope
import vault.medialibrary.inventory.persistence.InventoryScanRepository
import vault.medialibrary.inventory.scan.InventoryScanner
import vault.medialibrary.sync.SyncResult
import vault.medialibrary.sync.activities.InventoryActivities
import vault.medialibrary.sync.temporal.ActivityBoundaryInterceptor
import vault.medialibrary.sync.workflows.ConnectionScanWorkflow
import vault.medialibrary.sync.workflows.ConnectionScanWorkflowImpl
import vault.medialibrary.sync.workflows.ConnectionSyncCommand
import vault.medialibrary.sync.workflows.IdentificationBatch
import vault.medialibrary.sync.workflows.SyncPass
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertFailsWith

@Timeout(60)
internal class InventoryWorkflowTests : ApplicationIntegrationTest() {
    @Autowired lateinit var policy: IdentificationPolicy

    @Autowired lateinit var inventory: InventoryScanRepository

    @Autowired lateinit var scanner: InventoryScanner

    @Autowired lateinit var activities: InventoryActivities

    @Autowired lateinit var interceptor: ActivityBoundaryInterceptor

    private fun testEnvironment(): TestWorkflowEnvironment = TestWorkflowEnvironment.newInstance(
        TestEnvironmentOptions
            .newBuilder()
            .setWorkerFactoryOptions(
                WorkerFactoryOptions
                    .newBuilder()
                    .setWorkerInterceptors(interceptor)
                    .build(),
            ).build(),
    )

    @Test
    fun `workflow and activity contracts round trip through the standard Temporal converter`() {
        Browser().login()
        val scope = ScanScope(request(), 42)
        val converter = DefaultDataConverter.newDefaultInstance()
        val entryId = UUID.randomUUID()
        val summary = SyncResult(identified = 1, unresolved = 2, failed = 3, skipped = 4, removed = 5)
        val contracts = listOf(
            ConnectionSyncCommand(scope.request.userId, scope.request.connectionId, "identify"),
            scope,
            SyncPass(scope, policy),
            IdentificationBatch(scope, policy, entryId, summary),
            IdentificationCommand(scope, entryId, policy),
            summary,
        )
        for (value in contracts) {
            val type = value.javaClass
            val payload = converter.toPayload(value).orElseThrow()
            assertThat(converter.fromPayload(payload, type, type)).isEqualTo(value)
            assertThat(payload.data.toStringUtf8()).doesNotContain(
                "\"connection\"",
                "accessToken",
                "clientSecret",
                "credentials",
                "apiKey",
                "\"name\"",
                "\"hash\"",
            )
        }
    }

    @Test
    fun `lost completion acknowledgement returns committed completion without rescanning and history replays`() {
        Browser().login()
        val previous = scope()
        inventory.initialize(previous)
        scanner.scan(previous, 1, Instant.now().plusSeconds(30)) {}
        provider.torrentStatus = 204
        val calls = provider.torrentCalls.get()
        val lost = AtomicBoolean()
        val operations =
            object : InventoryActivities by activities {
                override fun scan(scope: ScanScope): Long {
                    val removed = activities.scan(scope)
                    if (lost.compareAndSet(
                            false,
                            true,
                        )
                    ) {
                        throw ApplicationFailure.newFailure("Synthetic lost ack", "LostAck")
                    }
                    return removed
                }
            }
        testEnvironment().use { environment ->
            val worker = environment.newWorker("inventory-test")
            worker.registerWorkflowImplementationTypes(ConnectionScanWorkflowImpl::class.java)
            worker.registerActivitiesImplementations(operations)
            environment.start()
            val id = "inventory-test-${UUID.randomUUID()}"
            assertThat(stub(environment, id).scan(scope())).isEqualTo(3L)
            assertThat(provider.torrentCalls.get()).isEqualTo(calls + 1)
            assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM inventory_entry")).isEqualTo(3)
            assertThat(open()).isFalse()
            val history = environment.workflowClient.fetchHistory(id)
            WorkflowReplayer.replayWorkflowExecution(history, ConnectionScanWorkflowImpl::class.java)
            assertThat(provider.torrentCalls.get()).isEqualTo(calls + 1)
            val text = history.toJson(false)
            for (secret in listOf("access-", "refresh-", "client_secret", "原始 Title", "PRIVATE_")) {
                assertThat(text.contains(secret)).withFailMessage(secret).isFalse()
            }
        }
    }

    @Test
    fun `non-downloaded entries are skipped without failing the scan`() {
        Browser().login()
        provider.downloadingTorrent = true
        testEnvironment().use { environment ->
            val worker = environment.newWorker("inventory-test")
            worker.registerWorkflowImplementationTypes(ConnectionScanWorkflowImpl::class.java)
            worker.registerActivitiesImplementations(activities)
            environment.start()
            stub(environment).scan(scope())
            assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM inventory_entry")).isEqualTo(2)
            assertThat(open()).isFalse()
        }
    }

    @Test
    fun `non-retryable scan failure fails without retrying and closes write permission`() {
        Browser().login()
        provider.torrentStatus = 400
        testEnvironment().use { environment ->
            val worker = environment.newWorker("inventory-test")
            worker.registerWorkflowImplementationTypes(ConnectionScanWorkflowImpl::class.java)
            worker.registerActivitiesImplementations(activities)
            environment.start()
            assertFailsWith<WorkflowFailedException> { stub(environment).scan(scope()) }
            assertThat(provider.torrentCalls.get()).isEqualTo(1)
            assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM inventory_entry")).isEqualTo(0)
            assertThat(open()).isFalse()
        }
    }

    @Test
    fun `provider throttling honors Retry-After and never persists its private error body`() {
        Browser().login()
        provider.torrentStatus = 429
        provider.torrentRetryAfter = "2"
        val starts = CopyOnWriteArrayList<Long>()
        val overallDeadline = AtomicReference<Instant>()
        val operations =
            object : InventoryActivities by activities {
                override fun scan(scope: ScanScope): Long {
                    starts.add(
                        Activity
                            .getExecutionContext()
                            .info.startedTimestamp,
                    )
                    val info = Activity.getExecutionContext().info
                    overallDeadline.set(Instant.ofEpochMilli(info.scheduledTimestamp).plus(info.scheduleToCloseTimeout))
                    return try {
                        activities.scan(scope)
                    } finally {
                        provider.torrentStatus = 200
                    }
                }
            }
        testEnvironment().use { environment ->
            val worker = environment.newWorker("inventory-test")
            worker.registerWorkflowImplementationTypes(ConnectionScanWorkflowImpl::class.java)
            worker.registerActivitiesImplementations(operations)
            environment.start()
            val id = "inventory-test-${UUID.randomUUID()}"
            val command = request()
            stub(
                environment,
                id,
            ).scan(scope(command.copy(policy = command.policy.copy(totalTimeout = command.policy.attemptTimeout))))
            assertThat(starts.size).isEqualTo(2)
            assertThat(starts[1] - starts[0]).isGreaterThanOrEqualTo(2000)
            assertThat(
                environment.workflowClient
                    .fetchHistory(id)
                    .toJson(false)
                    .contains("PRIVATE_TORRENT_BODY"),
            ).isFalse()
            assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM inventory_entry")).isEqualTo(3)
            assertThat(
                jdbc
                    .queryForObject<OffsetDateTime>(
                        "SELECT scan_lease_until FROM inventory_sync",
                    )!!
                    .toInstant(),
            ).isEqualTo(overallDeadline.get())
            assertThat(open()).isFalse()
        }
    }

    @Test
    fun `cancelled Activity remains cancellation and cleanup still runs`() {
        Browser().login()
        val entered = CountDownLatch(1)
        val operations =
            object : InventoryActivities by activities {
                override fun scan(scope: ScanScope): Long {
                    entered.countDown()
                    while (true) {
                        Activity.getExecutionContext().heartbeat("waiting-for-test-cancellation")
                        Thread.sleep(20)
                    }
                }
            }
        testEnvironment().use { environment ->
            val worker = environment.newWorker("inventory-test")
            worker.registerWorkflowImplementationTypes(ConnectionScanWorkflowImpl::class.java)
            worker.registerActivitiesImplementations(operations)
            environment.start()
            val workflow = stub(environment)
            WorkflowClient.start(workflow::scan, scope())
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue()
            val handle = WorkflowStub.fromTyped(workflow)
            handle.cancel()
            val error = assertFailsWith<WorkflowFailedException> { handle.getResult(Void::class.java) }
            assertThat(error.cause).isInstanceOf(CanceledFailure::class.java)
            assertThat(open()).isFalse()
        }
    }

    @Test
    fun `a replacement worker resumes history after the scan without issuing more provider requests`() {
        Browser().login()
        // Worker failover needs real-server sticky-queue expiry, not the in-memory service.
        TestWorkflowEnvironment.startLocal().use { environment ->
            val first = WorkerFactory.newInstance(environment.workflowClient)
            val saved = CountDownLatch(1)
            val release = CountDownLatch(1)
            val operations =
                object : InventoryActivities by activities {
                    override fun scan(scope: ScanScope): Long {
                        activities.scan(scope)
                        saved.countDown()
                        release.await(10, TimeUnit.SECONDS)
                        throw ApplicationFailure.newFailure(
                            "Synthetic worker stopped before acknowledgement",
                            "WorkerStopped",
                        )
                    }
                }
            val worker = first.newWorker("inventory-test")
            worker.registerWorkflowImplementationTypes(ConnectionScanWorkflowImpl::class.java)
            worker.registerActivitiesImplementations(operations)
            first.start()
            try {
                val workflow = stub(environment)
                WorkflowClient.start(workflow::scan, scope())
                assertThat(saved.await(10, TimeUnit.SECONDS)).isTrue()
                first.shutdownNow()
                release.countDown()
                first.awaitTermination(10, TimeUnit.SECONDS)
                val second = WorkerFactory.newInstance(environment.workflowClient)
                val replacement = second.newWorker("inventory-test")
                replacement.registerWorkflowImplementationTypes(ConnectionScanWorkflowImpl::class.java)
                replacement.registerActivitiesImplementations(activities)
                second.start()
                try {
                    WorkflowStub.fromTyped(workflow).getResult(20, TimeUnit.SECONDS, Void::class.java)
                    assertThat(provider.torrentCalls.get()).isEqualTo(3)
                    assertThat(open()).isFalse()
                } finally {
                    second.shutdownNow()
                    second.awaitTermination(10, TimeUnit.SECONDS)
                }
            } finally {
                release.countDown()
                first.shutdownNow()
                first.awaitTermination(10, TimeUnit.SECONDS)
            }
        }
    }

    private fun scope(request: ScanRequest = request()) = ScanScope(request, inventory.allocateEpoch())

    private fun request(): ScanRequest = inventory.request(
        localUserId(),
        connectionId(),
        ScanPolicy(
            pageSize = 1,
            attemptTimeout = Duration.ofSeconds(30),
            totalTimeout = Duration.ofSeconds(120),
            heartbeatTimeout = Duration.ofSeconds(1),
            maxAttempts = 3,
            cleanupTimeout = Duration.ofMinutes(2),
        ),
    )

    private fun open(): Boolean = jdbc.queryForObject<Boolean>("SELECT scan_open FROM inventory_sync")!!

    private fun stub(
        environment: TestWorkflowEnvironment,
        id: String = "inventory-test-${UUID.randomUUID()}",
    ): ConnectionScanWorkflow = environment.workflowClient.newWorkflowStub(
        ConnectionScanWorkflow::class.java,
        WorkflowOptions
            .newBuilder()
            .setWorkflowId(id)
            .setTaskQueue("inventory-test")
            .build(),
    )
}
