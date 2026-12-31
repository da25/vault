package vault.medialibrary.sync.execution

import com.google.protobuf.Timestamp
import io.temporal.api.common.v1.Memo
import io.temporal.api.enums.v1.WorkflowExecutionStatus
import io.temporal.api.workflow.v1.WorkflowExecutionInfo
import io.temporal.client.WorkflowClient
import org.springframework.stereotype.Component
import vault.medialibrary.sync.SYNC_MEMO_RESULT
import vault.medialibrary.sync.Sync
import vault.medialibrary.sync.SyncResult
import vault.medialibrary.sync.SyncState
import java.time.Clock
import java.time.Instant
import java.util.UUID

@Component
internal class SyncExecutionMapper(
    private val client: WorkflowClient,
    private val clock: Clock,
) {
    fun toSync(info: WorkflowExecutionInfo, connectionId: UUID): Sync {
        val state = state(info.status)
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
            result = readResult(info.memo),
        )
    }

    private fun readResult(memo: Memo): SyncResult? {
        val payload = memo.fieldsMap[SYNC_MEMO_RESULT] ?: return null
        return client.options.dataConverter.fromPayload(
            payload,
            SyncResult::class.java,
            SyncResult::class.java,
        )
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
