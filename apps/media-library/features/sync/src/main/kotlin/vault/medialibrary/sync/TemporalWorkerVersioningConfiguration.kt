package vault.medialibrary.sync

import io.temporal.common.VersioningBehavior
import io.temporal.common.WorkerDeploymentVersion
import io.temporal.spring.boot.TemporalOptionsCustomizer
import io.temporal.worker.WorkerDeploymentOptions
import io.temporal.worker.WorkerOptions
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * Enables Temporal Worker Deployment Versioning when running as a Serverless Worker on GCP Cloud Run Worker Pools.
 * Inactive in local development and tests unless both deployment name and build ID are configured.
 */
@Configuration
@ConditionalOnExpression(
    "!'${'$'}{app.sync.deployment-name:}'.isEmpty() && !'${'$'}{app.sync.build-id:}'.isEmpty()",
)
internal class TemporalWorkerVersioningConfiguration {
    @Bean
    fun workerDeploymentVersioningCustomizer(
        @Value("\${app.sync.deployment-name}") deploymentName: String,
        @Value("\${app.sync.build-id}") buildId: String,
    ): TemporalOptionsCustomizer<WorkerOptions.Builder> = TemporalOptionsCustomizer { builder ->
        builder.setDeploymentOptions(
            WorkerDeploymentOptions
                .newBuilder()
                .setUseVersioning(true)
                .setVersion(WorkerDeploymentVersion(deploymentName, buildId))
                .setDefaultVersioningBehavior(VersioningBehavior.PINNED)
                .build(),
        )
    }
}
