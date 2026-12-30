package vault.medialibrary.sync

import io.mockk.every
import io.mockk.mockk
import io.temporal.testing.TemporalDevServerOptions
import io.temporal.testing.TestWorkflowEnvironment
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import vault.medialibrary.connection.LinkedAccountRepository
import vault.medialibrary.sync.execution.SyncExecutionMapper
import vault.medialibrary.sync.execution.SyncQueries
import vault.medialibrary.sync.temporal.SyncProperties
import vault.medialibrary.sync.temporal.syncWorkflowOptions
import java.time.Clock
import java.util.UUID

@Timeout(60)
internal class SyncHistoryTests {
    @Test
    fun `a newly started run does not displace older runs across history pages`() {
        TestWorkflowEnvironment.startLocal(TemporalDevServerOptions.newBuilder().build()).use { environment ->
            val user = UUID.randomUUID()
            val accounts = List(4) { UUID.randomUUID() }
            val connections = mockk<LinkedAccountRepository>()
            every { connections.ownedIds(user) } returns accounts
            val client = environment.workflowClient
            val settings = SyncProperties("history")
            val queries =
                SyncQueries(client, connections, settings, SyncExecutionMapper(client, clock = Clock.systemUTC()))

            fun start(id: UUID): UUID {
                val options = syncWorkflowOptions(user, id, settings.taskQueue)
                    .toBuilder()
                    .setMemo(mapOf("connectionId" to UUID.randomUUID().toString()))
                    .build()
                return UUID.fromString(client.newUntypedWorkflowStub("HistoryFixture", options).start().runId)
            }

            fun awaitVisible(count: Int) {
                repeat(100) {
                    if (queries.list(user, null, SyncState.RUNNING, 10, null).items.size == count) {
                        return
                    }
                    Thread.sleep(100)
                }
                error("Expected $count visible executions")
            }

            val original = accounts.take(3).map(::start)
            awaitVisible(3)
            val first = queries.list(user, null, SyncState.RUNNING, 2, null)
            assertThat(first.items).hasSize(2)
            start(accounts.last())
            awaitVisible(4)
            val next = queries.list(user, null, SyncState.RUNNING, 2, requireNotNull(first.nextCursor))
            val history = first.items + next.items
            assertThat(history.map { it.id }).containsExactlyInAnyOrderElementsOf(original)
            assertThat(history.associate { it.id to it.connectionId }).isEqualTo(original.zip(accounts).toMap())
        }
    }
}
