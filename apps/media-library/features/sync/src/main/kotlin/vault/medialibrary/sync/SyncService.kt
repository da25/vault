package vault.medialibrary.sync

import com.google.protobuf.ByteString
import com.google.protobuf.Timestamp
import io.github.oshai.kotlinlogging.KotlinLogging
import io.temporal.api.common.v1.Memo
import io.temporal.api.enums.v1.WorkflowExecutionStatus
import io.temporal.api.workflow.v1.WorkflowExecutionInfo
import io.temporal.api.workflowservice.v1.ListWorkflowExecutionsRequest
import io.temporal.client.WorkflowClient
import io.temporal.client.WorkflowNotFoundException
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import vault.medialibrary.CursorPage
import vault.medialibrary.DomainException
import vault.medialibrary.connection.ConnectionRepository
import vault.medialibrary.identification.IdentificationPolicy
import vault.medialibrary.inventory.InventoryRepository
import vault.medialibrary.inventory.ScanPolicy
import java.time.Clock
import java.time.Instant
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit

private val logger = KotlinLogging.logger {}
private val CURSOR_ENCODER = Base64.getUrlEncoder().withoutPadding()
private val CURSOR_DECODER = Base64.getUrlDecoder()

class InvalidSyncCursor : DomainException(HttpStatus.BAD_REQUEST, "Invalid sync pagination cursor")

class SyncNotFound : DomainException(HttpStatus.NOT_FOUND, "No retained sync execution was found")

@Service
internal class SyncService(
    private val client: WorkflowClient,
    private val inventory: InventoryRepository,
    private val connections: ConnectionRepository,
    private val policy: ScanPolicy,
    private val settings: SyncSettings,
    private val identification: IdentificationPolicy,
    private val clock: Clock = Clock.systemUTC(),
) {
    fun start(userId: UUID, connectionIds: Set<UUID>): List<Sync> {
        val requests = inventory.scanRequests(userId, connectionIds, policy).sortedBy { it.connectionId }
        return requests.map { request ->
            val command =
                ConnectionSyncCommand(
                    request = request,
                    identification = identification,
                    identificationTaskQueue = settings.identificationTaskQueue,
                )
            val workflow =
                client.newWorkflowStub(
                    ConnectionSyncWorkflow::class.java,
                    syncWorkflowOptions(userId, request.connectionId, settings.taskQueue),
                )
            val batch = client.newSignalWithStartRequest()
            batch.add(workflow::sync, command)
            batch.add(workflow::requestResync)
            val execution = client.signalWithStart(batch)
            logger.atInfo {
                message = "Connection sync accepted by Temporal"
                payload =
                    mapOf(
                        "workflowId" to execution.workflowId,
                        "runId" to execution.runId,
                        "connectionId" to request.connectionId,
                    )
            }
            Sync(
                id = UUID.fromString(execution.runId),
                connectionId = request.connectionId,
                status = SyncState.RUNNING,
                startedAt = clock.instant(),
                finishedAt = null,
                result = null,
            )
        }
    }

    fun list(userId: UUID, connectionId: UUID?, status: SyncState?, limit: Int, cursor: String?): CursorPage<Sync> {
        val targetConnectionIds =
            if (connectionId != null) {
                connections.summary(userId, connectionId)
                listOf(connectionId)
            } else {
                connections.findByUserId(userId).map { it.id }
            }
        if (targetConnectionIds.isEmpty()) {
            return CursorPage()
        }
        val query = buildVisibilityQuery(userId, targetConnectionIds, status)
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
        val visibilityItems = response.executionsList.map { info -> toSync(info, fetchResultFallback = false) }
        val items =
            if (cursor.isNullOrBlank()) {
                mergeLatestConsistent(userId, targetConnectionIds, status, visibilityItems, limit)
            } else {
                visibilityItems
            }
        val nextCursor =
            if (!response.nextPageToken.isEmpty) {
                CURSOR_ENCODER.encodeToString(response.nextPageToken.toByteArray())
            } else {
                null
            }
        return CursorPage(items = items, nextCursor = nextCursor)
    }

    /**
     * Temporal's Visibility index (`ListWorkflowExecutions`) is eventually consistent and can lag
     * behind a newly started workflow by 0.5–2s. On page 1, merge strongly consistent `describe()`
     * snapshots for each target connection's latest execution so callers immediately observe new runs.
     */
    private fun mergeLatestConsistent(
        userId: UUID,
        connectionIds: List<UUID>,
        statusFilter: SyncState?,
        visibilityItems: List<Sync>,
        limit: Int,
    ): List<Sync> {
        val byId = LinkedHashMap<UUID, Sync>(visibilityItems.size + connectionIds.size)
        for (connectionId in connectionIds) {
            val latest = describeLatest(userId, connectionId) ?: continue
            if (statusFilter == null || latest.status == statusFilter) {
                byId[latest.id] = latest
            }
        }
        for (item in visibilityItems) {
            byId.putIfAbsent(item.id, item)
        }
        return byId.values
            .sortedByDescending { it.startedAt }
            .take(limit)
    }

    private fun describeLatest(userId: UUID, connectionId: UUID): Sync? {
        val target = workflowTarget(connectionSyncWorkflowId(userId, connectionId), null)
        return try {
            val info =
                client
                    .newUntypedWorkflowStub(target)
                    .describe()
                    .rawDescription.workflowExecutionInfo
            toSync(info, fetchResultFallback = false)
        } catch (_: WorkflowNotFoundException) {
            null
        }
    }

    fun get(userId: UUID, id: UUID): Sync {
        val info = findOwnedExecution(userId, id)
        return toSync(info, fetchResultFallback = true)
    }

    fun cancel(userId: UUID, id: UUID): Sync {
        val info = findOwnedExecution(userId, id)
        // Require a pinned run: never cancel a replacement execution through a stale browser request.
        client
            .newUntypedWorkflowStub(workflowTarget(info.execution.workflowId, id.toString()))
            .cancel()
        return get(userId, id)
    }

    private fun findOwnedExecution(userId: UUID, runId: UUID): WorkflowExecutionInfo {
        val ownedIds = connections.findByUserId(userId).map { it.id }
        for (connectionId in ownedIds) {
            val target = workflowTarget(connectionSyncWorkflowId(userId, connectionId), runId.toString())
            try {
                return client
                    .newUntypedWorkflowStub(target)
                    .describe()
                    .rawDescription.workflowExecutionInfo
            } catch (_: WorkflowNotFoundException) {
                // Not on this connection; inspect the remaining owned connections.
            }
        }
        throw SyncNotFound()
    }

    private fun buildVisibilityQuery(userId: UUID, connectionIds: List<UUID>, status: SyncState?): String =
        buildString {
            append("(")
            connectionIds.forEachIndexed { index, id ->
                if (index > 0) {
                    append(" OR ")
                }
                append("WorkflowId = '")
                append(connectionSyncWorkflowId(userId, id))
                append("'")
            }
            append(")")
            if (status != null) {
                append(" AND ExecutionStatus = '")
                append(status.visibilityValue)
                append("'")
            }
        }

    private fun toSync(info: WorkflowExecutionInfo, fetchResultFallback: Boolean): Sync {
        val state = state(info.status)
        val connectionId = readConnectionId(info)
        var result = readResult(info.memo)
        if (result == null && fetchResultFallback && state == SyncState.COMPLETED) {
            result =
                client
                    .newUntypedWorkflowStub(workflowTarget(info.execution.workflowId, info.execution.runId))
                    .getResult(
                        settings.resultTimeout.toMillis(),
                        TimeUnit.MILLISECONDS,
                        SyncResult::class.java,
                    )
        }
        return Sync(
            id = UUID.fromString(info.execution.runId),
            connectionId = connectionId,
            status = state,
            startedAt =
            if (info.hasStartTime()) {
                toInstant(info.startTime)
            } else {
                clock.instant()
            },
            finishedAt =
            if (info.hasCloseTime()) {
                toInstant(info.closeTime)
            } else {
                null
            },
            result = result,
        )
    }

    private fun readConnectionId(info: WorkflowExecutionInfo): UUID {
        val payload = info.memo.fieldsMap[SYNC_MEMO_CONNECTION_ID]
        if (payload != null) {
            val raw =
                client.options.dataConverter.fromPayload(
                    payload,
                    String::class.java,
                    String::class.java,
                )
            if (raw != null) {
                return UUID.fromString(raw)
            }
        }
        return UUID.fromString(info.execution.workflowId.substringAfterLast('/'))
    }

    private fun readResult(memo: Memo): SyncResult? {
        val payload = memo.fieldsMap[SYNC_MEMO_RESULT] ?: return null
        return client.options.dataConverter.fromPayload(
            payload,
            SyncResult::class.java,
            SyncResult::class.java,
        )
    }

    private fun decodeCursor(cursor: String): ByteString = try {
        ByteString.copyFrom(CURSOR_DECODER.decode(cursor))
    } catch (_: IllegalArgumentException) {
        throw InvalidSyncCursor()
    }

    private fun toInstant(timestamp: Timestamp): Instant =
        Instant.ofEpochSecond(timestamp.seconds, timestamp.nanos.toLong())

    private fun state(status: WorkflowExecutionStatus): SyncState = when (status) {
        WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_RUNNING,
        WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_CONTINUED_AS_NEW,
        -> SyncState.RUNNING

        WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_PAUSED -> SyncState.PAUSED

        WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_COMPLETED -> SyncState.COMPLETED

        WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_FAILED -> SyncState.FAILED

        WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_CANCELED -> SyncState.CANCELED

        WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_TERMINATED -> SyncState.TERMINATED

        WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_TIMED_OUT -> SyncState.TIMED_OUT

        else -> throw IllegalStateException("Unsupported Temporal workflow status")
    }
}
