package vault.medialibrary

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.ApplicationListener
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.Ordered
import org.springframework.web.filter.OncePerRequestFilter

private const val DEFAULT_BUILD_SHA = "dev"
private const val BUILD_HEADER = "X-Vault-Build"
private const val CLOUD_RUN_REVISION_ENV = "K_REVISION"
private val VALID_BUILD_SHA = Regex("^(dev|[0-9a-f]{7,64})$")

internal fun normalizeBuildSha(raw: String?): String =
    raw?.trim()?.takeIf { VALID_BUILD_SHA.matches(it) } ?: DEFAULT_BUILD_SHA

@Configuration(proxyBeanMethods = false)
class BuildMetadataConfiguration {
    private val logger = LoggerFactory.getLogger(BuildMetadataConfiguration::class.java)

    @Bean
    fun buildHeaderFilter(
        @Value("\${app.build.sha:dev}") rawBuildSha: String,
    ): FilterRegistrationBean<OncePerRequestFilter> {
        val buildSha = normalizeBuildSha(rawBuildSha)
        val filter =
            object : OncePerRequestFilter() {
                override fun doFilterInternal(
                    request: HttpServletRequest,
                    response: HttpServletResponse,
                    filterChain: FilterChain,
                ) {
                    response.setHeader(BUILD_HEADER, buildSha)
                    filterChain.doFilter(request, response)
                }
            }
        return FilterRegistrationBean<OncePerRequestFilter>(filter).apply {
            order = Ordered.HIGHEST_PRECEDENCE
        }
    }

    @Bean
    fun buildIdentityStartupLogger(
        @Value("\${spring.application.name:media-library}") appName: String,
        @Value("\${app.build.sha:dev}") rawBuildSha: String,
        @Value("\${app.build.id:local}") buildId: String,
    ): ApplicationListener<ApplicationReadyEvent> {
        val buildSha = normalizeBuildSha(rawBuildSha)
        val cloudRunRevision = System.getenv(CLOUD_RUN_REVISION_ENV)?.takeIf { it.isNotBlank() }
        return ApplicationListener {
            val event =
                logger
                    .atInfo()
                    .addKeyValue("service", appName)
                    .addKeyValue("buildSha", buildSha)
                    .addKeyValue("buildId", buildId)
            cloudRunRevision?.let { event.addKeyValue("cloudRunRevision", it) }
            event.log("Application ready")
        }
    }
}
