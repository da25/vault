package vault.medialibrary.sync

import io.grpc.Status
import io.mockk.every
import io.mockk.mockk
import io.temporal.api.common.v1.WorkflowExecution
import io.temporal.client.WorkflowClient
import io.temporal.client.WorkflowOptions
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import vault.medialibrary.inventory.persistence.InventoryScanRepository
import vault.medialibrary.inventory.persistence.ScanTarget
import vault.medialibrary.sync.execution.SyncCommands
import vault.medialibrary.sync.execution.SyncStartFailure
import vault.medialibrary.sync.execution.SyncStartIssue
import vault.medialibrary.sync.temporal.SyncProperties
import vault.medialibrary.sync.workflows.ConnectionSyncWorkflow
import java.time.Clock
import java.util.UUID

internal class SyncCommandsTests {
    @Test
    fun `lost acknowledgement preserves confirmed starts and later accounts still run`() {
        val client = mockk<WorkflowClient>()
        val inventory = mockk<InventoryScanRepository>()
        val user = UUID.randomUUID()
        val accounts = List(3) { UUID.randomUUID() }
        val commands = SyncCommands(client, inventory, SyncProperties("scan"), mockk(), clock = Clock.systemUTC())
        every { inventory.scanTargets(user, accounts.toSet()) } returns
            accounts.map { ScanTarget(it, UUID.randomUUID(), false) }
        every { client.newWorkflowStub(ConnectionSyncWorkflow::class.java, any<WorkflowOptions>()) } returns mockk()
        every { client.newSignalWithStartRequest() } answers { mockk(relaxUnitFun = true) }
        fun execution() = WorkflowExecution.newBuilder().setRunId(UUID.randomUUID().toString()).build()
        every { client.signalWithStart(any()) } returns execution() andThenThrows
            Status.DEADLINE_EXCEEDED.asRuntimeException() andThen execution()

        val submission = commands.start(user, accounts.toSet())
        assertThat(submission.items.map { it.connectionId }).containsExactly(accounts.first(), accounts.last())
        assertThat(submission.failures).containsExactly(SyncStartFailure(accounts[1], SyncStartIssue.UNCONFIRMED))
    }
}
