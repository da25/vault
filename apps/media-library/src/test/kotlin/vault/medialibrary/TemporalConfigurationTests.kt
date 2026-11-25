package vault.medialibrary

import io.temporal.activity.ActivityInterface
import io.temporal.activity.ActivityOptions
import io.temporal.client.WorkflowClient
import io.temporal.client.WorkflowOptions
import io.temporal.common.RetryOptions
import io.temporal.failure.ApplicationFailure
import io.temporal.spring.boot.autoconfigure.RootNamespaceAutoConfiguration
import io.temporal.spring.boot.autoconfigure.ServiceStubsAutoConfiguration
import io.temporal.spring.boot.autoconfigure.TestServerAutoConfiguration
import io.temporal.testing.TestWorkflowEnvironment
import io.temporal.testing.WorkflowReplayer
import io.temporal.worker.WorkerFactory
import io.temporal.workflow.Workflow
import io.temporal.workflow.WorkflowInterface
import io.temporal.workflow.WorkflowMethod
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.Bean
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger

internal class TemporalConfigurationTests {
    private val contextRunner = ApplicationContextRunner().withConfiguration(
        AutoConfigurations.of(
            TestServerAutoConfiguration::class.java,
            ServiceStubsAutoConfiguration::class.java,
            RootNamespaceAutoConfiguration::class.java,
        ),
    )

    @Test
    fun `Temporal stays inactive without connection settings`() {
        contextRunner.run { context ->
            assertThat(context).hasNotFailed()
            assertThat(context).doesNotHaveBean(WorkflowClient::class.java)
            assertThat(context).doesNotHaveBean(WorkerFactory::class.java)
            assertThat(context).doesNotHaveBean(TestWorkflowEnvironment::class.java)
        }
    }

    @Test
    fun `Spring wires a worker and activity retries replay without repeating the activity`() {
        contextRunner.withUserConfiguration(SmokeConfiguration::class.java)
            .withPropertyValues(
                "spring.temporal.test-server.enabled=true",
                "spring.temporal.workers[0].task-queue=bootstrap-test",
                "spring.temporal.workers[0].workflow-classes[0]=${SmokeWorkflowImpl::class.java.name}",
                "spring.temporal.workers[0].activity-beans[0]=smokeActivity",
            ).run { context ->
                assertThat(context).hasNotFailed()
                val environment = context.getBean(TestWorkflowEnvironment::class.java)
                assertThat(context.getBean(WorkerFactory::class.java)).isSameAs(environment.workerFactory)
                // ApplicationContextRunner does not publish Boot's ApplicationReadyEvent.
                environment.start()
                val client = context.getBean(WorkflowClient::class.java)
                val workflow = client.newWorkflowStub(
                    SmokeWorkflow::class.java,
                    WorkflowOptions.newBuilder()
                        .setWorkflowId("bootstrap-smoke")
                        .setTaskQueue("bootstrap-test")
                        .setWorkflowExecutionTimeout(Duration.ofSeconds(30))
                        .build(),
                )
                assertThat(workflow.execute()).isEqualTo("ready")
                val activity = context.getBean(SmokeActivityImpl::class.java)
                assertThat(activity.attempts.get()).isEqualTo(2)

                WorkflowReplayer.replayWorkflowExecution(
                    client.fetchHistory("bootstrap-smoke"),
                    SmokeWorkflowImpl::class.java,
                )
                assertThat(activity.attempts.get()).isEqualTo(2)
            }
    }

    @TestConfiguration(proxyBeanMethods = false)
    class SmokeConfiguration {
        @Bean
        fun smokeActivity(): SmokeActivityImpl = SmokeActivityImpl()
    }

    @WorkflowInterface
    interface SmokeWorkflow {
        @WorkflowMethod
        fun execute(): String
    }

    class SmokeWorkflowImpl : SmokeWorkflow {
        override fun execute(): String {
            val activity = Workflow.newActivityStub(
                SmokeActivity::class.java,
                ActivityOptions.newBuilder()
                    .setStartToCloseTimeout(Duration.ofSeconds(5))
                    .setRetryOptions(
                        RetryOptions.newBuilder()
                            .setInitialInterval(Duration.ofMillis(10))
                            .setMaximumAttempts(2)
                            .build(),
                    ).build(),
            )
            return activity.check()
        }
    }

    @ActivityInterface
    interface SmokeActivity {
        fun check(): String
    }

    class SmokeActivityImpl : SmokeActivity {
        val attempts = AtomicInteger()

        override fun check(): String {
            if (attempts.incrementAndGet() == 1) {
                throw ApplicationFailure.newFailure("Synthetic transient failure", "SyntheticTransient")
            }
            return "ready"
        }
    }
}
