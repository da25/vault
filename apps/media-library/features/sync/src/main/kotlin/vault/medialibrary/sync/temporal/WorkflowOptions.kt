package vault.medialibrary.sync.temporal

import io.temporal.api.enums.v1.ParentClosePolicy
import io.temporal.api.enums.v1.WorkflowIdReusePolicy
import io.temporal.client.WorkflowOptions
import io.temporal.client.WorkflowTargetOptions
import io.temporal.workflow.ChildWorkflowCancellationType
import io.temporal.workflow.ChildWorkflowOptions
import vault.medialibrary.sync.workflows.connectionSyncWorkflowId
import java.util.UUID

internal fun childWorkflowOptions(workflowId: String, taskQueue: String): ChildWorkflowOptions = ChildWorkflowOptions
    .newBuilder()
    .setWorkflowId(workflowId)
    .setTaskQueue(taskQueue)
    .setParentClosePolicy(ParentClosePolicy.PARENT_CLOSE_POLICY_REQUEST_CANCEL)
    .setCancellationType(ChildWorkflowCancellationType.WAIT_CANCELLATION_COMPLETED)
    .build()

internal fun syncWorkflowOptions(userId: UUID, connectionId: UUID, taskQueue: String): WorkflowOptions = WorkflowOptions
    .newBuilder()
    .setWorkflowId(connectionSyncWorkflowId(userId, connectionId))
    .setTaskQueue(taskQueue)
    .setWorkflowIdReusePolicy(WorkflowIdReusePolicy.WORKFLOW_ID_REUSE_POLICY_ALLOW_DUPLICATE)
    .build()

internal fun scheduledWorkflowOptions(workflowId: String, taskQueue: String): WorkflowOptions = WorkflowOptions
    .newBuilder()
    .setWorkflowId(workflowId)
    .setTaskQueue(taskQueue)
    .build()

internal fun workflowTarget(workflowId: String, runId: String): WorkflowTargetOptions = WorkflowTargetOptions
    .newBuilder()
    .setWorkflowId(workflowId)
    .setRunId(runId)
    .build()
