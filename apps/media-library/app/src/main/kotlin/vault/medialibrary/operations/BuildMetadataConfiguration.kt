package vault.medialibrary.operations

import io.github.oshai.kotlinlogging.KotlinLogging
import jakarta.servlet.DispatcherType
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.ApplicationListener
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.Ordered

private const val DEFAULT_BUILD_SHA = "dev"
private val logger = KotlinLogging.logger {}
private val VALID_BUILD_SHA = Regex("^(dev|[0-9a-f]{7,64})$")

internal fun normalizeBuildSha(raw: String?): String =
    raw?.trim()?.takeIf { VALID_BUILD_SHA.matches(it) } ?: DEFAULT_BUILD_SHA

@ConfigurationProperties("app.build")
class BuildMetadata(
    sha: String?,
    val id: String = "local",
    val cloudRunRevision: String? = null,
) {
    val commit = normalizeBuildSha(sha)
}

@Configuration(proxyBeanMethods = false)
internal class BuildMetadataConfiguration(private val build: BuildMetadata) {
    @Bean
    fun requestDiagnostics(): FilterRegistrationBean<RequestDiagnosticsFilter> =
        FilterRegistrationBean(RequestDiagnosticsFilter(build.commit)).apply {
            // Inside Spring's HTTP observation, before Spring Security can reject the request.
            order = Ordered.HIGHEST_PRECEDENCE + 2
            setDispatcherTypes(DispatcherType.REQUEST, DispatcherType.ASYNC, DispatcherType.ERROR)
        }

    @Bean
    fun buildIdentityStartupLogger(
        @Value("\${spring.application.name:media-library}") appName: String,
    ): ApplicationListener<ApplicationReadyEvent> = ApplicationListener {
        logger.atInfo {
            message = "Application ready"
            payload = buildMap {
                put("service", appName)
                put("buildId", build.id)
                build.cloudRunRevision?.takeIf { it.isNotBlank() }?.let { put("cloudRunRevision", it) }
            }
        }
    }
}
