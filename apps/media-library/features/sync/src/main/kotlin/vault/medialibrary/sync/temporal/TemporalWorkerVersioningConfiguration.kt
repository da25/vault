package vault.medialibrary.sync.temporal

import io.temporal.common.VersioningBehavior
import io.temporal.common.WorkerDeploymentVersion
import io.temporal.spring.boot.TemporalOptionsCustomizer
import io.temporal.worker.WorkerDeploymentOptions
import io.temporal.worker.WorkerOptions
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = ["spring.temporal.start-workers"], havingValue = "true", matchIfMissing = true)
internal class TemporalWorkerVersioningConfiguration {
    @Bean
    fun workerDeploymentVersioningCustomizer(
        settings: SyncProperties,
    ): TemporalOptionsCustomizer<WorkerOptions.Builder> = TemporalOptionsCustomizer { builder ->
        if (settings.deploymentName.isNotBlank()) {
            builder.setDeploymentOptions(
                WorkerDeploymentOptions
                    .newBuilder()
                    .setUseVersioning(true)
                    .setVersion(WorkerDeploymentVersion(settings.deploymentName, settings.buildId))
                    .setDefaultVersioningBehavior(VersioningBehavior.PINNED)
                    .build(),
            )
        }
        builder
    }
}
