package vault.medialibrary.sync.execution

import com.google.protobuf.ByteString
import io.temporal.api.workflowservice.v1.ListWorkflowExecutionsRequest
import io.temporal.client.WorkflowClient
import io.temporal.client.WorkflowStub
import org.springframework.stereotype.Service
import vault.medialibrary.connection.LinkedAccountRepository
import vault.medialibrary.sync.Sync
import vault.medialibrary.sync.SyncResult
import vault.medialibrary.sync.SyncState
import vault.medialibrary.sync.temporal.SyncProperties
import vault.medialibrary.sync.temporal.workflowTarget
import vault.medialibrary.sync.workflows.connectionSyncWorkflowId
import vault.medialibrary.web.CursorPage
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit

private val CURSOR_ENCODER = Base64.getUrlEncoder().withoutPadding()
private val CURSOR_DECODER = Base64.getUrlDecoder()

class InvalidSyncCursorException : RuntimeException("Invalid sync pagination cursor")

@Service
internal class SyncQueries(
    private val client: WorkflowClient,
    private val connections: LinkedAccountRepository,
    private val settings: SyncProperties,
    private val mapper: SyncExecutionMapper,
) {
    fun list(userId: UUID, connectionId: UUID?, status: SyncState?, limit: Int, cursor: String?): CursorPage<Sync> {
        val targetConnectionIds =
            if (connectionId == null) {
                connections.ownedIds(userId)
            } else {
                connections.requireOwned(userId, connectionId)
                listOf(connectionId)
            }
        if (targetConnectionIds.isEmpty()) {
            return CursorPage()
        }
        val accountsByWorkflow = targetConnectionIds.associateBy { connectionSyncWorkflowId(userId, it) }
        val query = buildVisibilityQuery(accountsByWorkflow.keys, status)
        val request =
            ListWorkflowExecutionsRequest
                .newBuilder()
                .setNamespace(client.options.namespace)
                .setQuery(query)
                .setPageSize(limit)
                .apply {
                    if (!cursor.isNullOrBlank()) {
                        setNextPageToken(decodeCursor(cursor))
                    }
                }.build()
        val response = client.workflowServiceStubs.blockingStub().listWorkflowExecutions(request)
        // The visibility token advances past exactly these rows. Current runs are read by ID.
        val items = response.executionsList.map { info ->
            // A workflow memo is user-defined metadata. Only the owned workflow IDs establish membership.
            val account = accountsByWorkflow[info.execution.workflowId] ?: throw InvalidSyncCursorException()
            mapper.toSync(info, account)
        }
        val nextCursor =
            if (!response.nextPageToken.isEmpty) {
                CURSOR_ENCODER.encodeToString(response.nextPageToken.toByteArray())
            } else {
                null
            }
        return CursorPage(items = items, nextCursor = nextCursor)
    }

    fun get(userId: UUID, connectionId: UUID, id: UUID): Sync =
        describe(ownedRun(userId, connectionId, id), connectionId)

    fun ownedRun(userId: UUID, connectionId: UUID, id: UUID): WorkflowStub {
        connections.requireOwned(userId, connectionId)
        val workflowId = connectionSyncWorkflowId(userId, connectionId)
        return client.newUntypedWorkflowStub(workflowTarget(workflowId, id.toString()))
    }

    fun describe(run: WorkflowStub, connectionId: UUID): Sync {
        val sync = mapper.toSync(run.describe().rawDescription.workflowExecutionInfo, connectionId)
        if (sync.status != SyncState.COMPLETED || sync.result != null) {
            return sync
        }
        val result = run.getResult(settings.resultTimeout.toMillis(), TimeUnit.MILLISECONDS, SyncResult::class.java)
        return sync.copy(result = result)
    }

    private fun buildVisibilityQuery(workflowIds: Set<String>, status: SyncState?): String {
        val owned = workflowIds.joinToString(" OR ", "(", ")") { "WorkflowId = '$it'" }
        return status?.let { "$owned AND ExecutionStatus = '${it.visibilityValue}'" } ?: owned
    }

    private fun decodeCursor(cursor: String): ByteString = try {
        ByteString.copyFrom(CURSOR_DECODER.decode(cursor))
    } catch (_: IllegalArgumentException) {
        throw InvalidSyncCursorException()
    }
}
