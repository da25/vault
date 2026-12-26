package vault.medialibrary

import io.temporal.client.WorkflowClient
import io.temporal.client.WorkflowOptions
import io.temporal.spring.boot.autoconfigure.RootNamespaceAutoConfiguration
import io.temporal.spring.boot.autoconfigure.ServiceStubsAutoConfiguration
import io.temporal.spring.boot.autoconfigure.TestServerAutoConfiguration
import io.temporal.testing.TestWorkflowEnvironment
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.getBean
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.Bean
import vault.medialibrary.identification.IdentificationCommand
import vault.medialibrary.identification.IdentificationOutcome
import vault.medialibrary.inventory.ScanPolicy
import vault.medialibrary.inventory.ScanRequest
import vault.medialibrary.inventory.ScanScope
import vault.medialibrary.sync.ConnectionScanWorkflow
import vault.medialibrary.sync.IdentificationActivities
import vault.medialibrary.sync.InventoryActivities
import vault.medialibrary.sync.MaintenanceActivities
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

internal class TemporalConfigurationTests {
    private val contextRunner =
        ApplicationContextRunner().withConfiguration(
            AutoConfigurations.of(
                TestServerAutoConfiguration::class.java,
                ServiceStubsAutoConfiguration::class.java,
                RootNamespaceAutoConfiguration::class.java,
            ),
        )

    @Test
    fun `base configuration registers production workflows and named Activities`() {
        contextRunner
            .withInitializer(ConfigDataApplicationContextInitializer())
            .withUserConfiguration(InventoryWiringConfiguration::class.java)
            .withPropertyValues(
                "spring.config.location=classpath:application.yaml",
                "spring.profiles.active=test",
                "app.sync.task-queue=inventory",
                "spring.temporal.test-server.enabled=true",
            ).run { context ->
                assertThat(context).hasNotFailed()
                val environment = context.getBean<TestWorkflowEnvironment>()
                environment.start()
                val workflow =
                    context.getBean<WorkflowClient>().newWorkflowStub(
                        ConnectionScanWorkflow::class.java,
                        WorkflowOptions
                            .newBuilder()
                            .setWorkflowId("inventory-wiring")
                            .setTaskQueue("inventory")
                            .build(),
                    )
                workflow.scan(
                    ScanScope(
                        ScanRequest(
                            UUID.randomUUID(),
                            UUID.randomUUID(),
                            UUID.randomUUID(),
                            ScanPolicy(
                                pageSize = 1,
                                attemptTimeout = Duration.ofSeconds(30),
                                totalTimeout = Duration.ofSeconds(60),
                                heartbeatTimeout = Duration.ofSeconds(5),
                                maxAttempts = 1,
                                cleanupTimeout = Duration.ofMinutes(2),
                            ),
                        ),
                        1,
                    ),
                )
                assertThat(context.getBean<WiringActivities>().phases)
                    .containsExactly("initialize", "scan", "close")
                assertThat(
                    context
                        .getBean<WiringActivities>()
                        .virtualScan
                        .get(),
                ).isTrue()
            }
    }

    @TestConfiguration(proxyBeanMethods = false)
    class InventoryWiringConfiguration {
        @Bean
        fun inventoryActivities(): WiringActivities = WiringActivities()

        @Bean
        fun identificationActivities(): IdentificationActivities = object : IdentificationActivities {
            override fun select(scope: ScanScope, after: UUID?, limit: Int, identificationVersion: Int): List<UUID> =
                emptyList()

            override fun recordFailure(command: IdentificationCommand): IdentificationOutcome =
                IdentificationOutcome.FAILED

            override fun identify(command: IdentificationCommand): IdentificationOutcome = IdentificationOutcome.SKIPPED
        }

        @Bean
        fun maintenanceActivities(): MaintenanceActivities = object : MaintenanceActivities {
            override fun purgeExpiredAuthorizations(): Int = 0

            override fun purgeStaleEntries(batchSize: Int): Int = 0

            override fun backfillSimklMediaBatch(batchSize: Int): Int = 0
        }
    }

    class WiringActivities : InventoryActivities {
        val phases = CopyOnWriteArrayList<String>()
        val virtualScan = AtomicBoolean()

        override fun allocateEpoch(): Long {
            phases.add("allocate")
            return 1
        }

        override fun initialize(scope: ScanScope) {
            phases.add("initialize")
        }

        override fun scan(scope: ScanScope): Long {
            virtualScan.set(Thread.currentThread().isVirtual)
            phases.add("scan")
            return 0L
        }

        override fun close(scope: ScanScope) {
            phases.add("close")
        }
    }
}
