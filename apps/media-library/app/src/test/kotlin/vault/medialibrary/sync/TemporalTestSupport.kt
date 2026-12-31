package vault.medialibrary.sync

import io.temporal.testing.TestWorkflowExtension
import io.temporal.worker.NonDeterministicException
import io.temporal.worker.WorkerFactoryOptions
import io.temporal.worker.WorkflowImplementationOptions

/**
 * Builds an in-memory [TestWorkflowExtension] that forces history replay on every workflow task
 * (`workflowCacheSize = 0`) and fails immediately on any [NonDeterministicException].
 */
internal fun forcedReplayWorkflowExtension(vararg workflowTypes: Class<*>): TestWorkflowExtension =
    TestWorkflowExtension
        .newBuilder()
        .setWorkerFactoryOptions(
            WorkerFactoryOptions
                .newBuilder()
                .setWorkflowCacheSize(0)
                .build(),
        ).registerWorkflowImplementationTypes(
            WorkflowImplementationOptions
                .newBuilder()
                .setFailWorkflowExceptionTypes(NonDeterministicException::class.java)
                .build(),
            *workflowTypes,
        ).setDoNotStart(true)
        .build()
