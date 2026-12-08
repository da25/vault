package vault.medialibrary

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.Ordered
import org.springframework.web.filter.OncePerRequestFilter

private val VALID_BUILD_SHA = Regex("^(dev|[0-9a-f]{7,64})$")

internal fun normalizeBuildSha(raw: String?): String = raw?.trim()?.takeIf { VALID_BUILD_SHA.matches(it) } ?: "dev"

@Configuration(proxyBeanMethods = false)
class BuildMetadataConfiguration {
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
                    response.setHeader("X-Vault-Build", buildSha)
                    filterChain.doFilter(request, response)
                }
            }
        return FilterRegistrationBean<OncePerRequestFilter>(filter).apply {
            order = Ordered.HIGHEST_PRECEDENCE
        }
    }
}
