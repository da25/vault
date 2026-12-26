package vault.medialibrary.sync

import io.github.oshai.kotlinlogging.KotlinLogging
import io.temporal.api.enums.v1.WorkflowIdReusePolicy
import io.temporal.client.WorkflowClient
import io.temporal.client.WorkflowExecutionAlreadyStarted
import io.temporal.client.WorkflowOptions
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * Starts the one-time Simkl canonical media backfill workflow once per Temporal namespace.
 * Uses `WORKFLOW_ID_REUSE_POLICY_REJECT_DUPLICATE` so completed runs never re-execute.
 */
@Component
@ConditionalOnProperty(name = ["spring.temporal.start-workers"], matchIfMissing = true)
internal class SimklMediaBackfillStarter(
    private val workflowClient: WorkflowClient,
    private val settings: SyncSettings,
) {
    @EventListener(ApplicationReadyEvent::class)
    fun triggerOnce() {
        val options =
            WorkflowOptions
                .newBuilder()
                .setWorkflowId(SIMKL_MEDIA_BACKFILL_WORKFLOW_ID)
                .setTaskQueue(settings.taskQueue)
                .setWorkflowIdReusePolicy(WorkflowIdReusePolicy.WORKFLOW_ID_REUSE_POLICY_REJECT_DUPLICATE)
                .build()
        val workflow = workflowClient.newWorkflowStub(SimklMediaBackfillWorkflow::class.java, options)
        try {
            WorkflowClient.start(workflow::backfill)
            logger.atInfo {
                message = "Started one-time Simkl canonical media backfill workflow"
                payload = mapOf("workflowId" to SIMKL_MEDIA_BACKFILL_WORKFLOW_ID)
            }
        } catch (_: WorkflowExecutionAlreadyStarted) {
            logger.atDebug {
                message = "One-time Simkl canonical media backfill workflow already started or completed"
                payload = mapOf("workflowId" to SIMKL_MEDIA_BACKFILL_WORKFLOW_ID)
            }
        }
    }
}
