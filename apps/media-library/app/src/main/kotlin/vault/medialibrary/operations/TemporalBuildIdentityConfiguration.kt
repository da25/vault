package vault.medialibrary.operations

import io.temporal.client.WorkflowClientOptions
import io.temporal.spring.boot.TemporalOptionsCustomizer
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.net.InetAddress

private const val SHORT_SHA_LENGTH = 7

/**
 * Surfaces the Git build SHA in Temporal client and worker identity (visible in Temporal UI)
 * without enabling worker deployment versioning.
 */
@Configuration(proxyBeanMethods = false)
internal class TemporalBuildIdentityConfiguration {
    @Bean
    fun buildIdentityCustomizer(
        @Value("\${spring.application.name:media-library}") appName: String,
        build: BuildMetadata,
    ): TemporalOptionsCustomizer<WorkflowClientOptions.Builder> {
        val shortSha = build.commit.take(SHORT_SHA_LENGTH)
        val host =
            runCatching { InetAddress.getLocalHost().hostName }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: "unknown"
        val identity = "$appName-$shortSha@$host"
        return TemporalOptionsCustomizer { builder ->
            builder.setIdentity(identity)
        }
    }
}
