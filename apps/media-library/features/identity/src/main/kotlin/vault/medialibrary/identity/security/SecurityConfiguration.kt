package vault.medialibrary.identity.security

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpStatus
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.invoke
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.access.AccessDeniedHandler
import org.springframework.security.web.authentication.HttpStatusEntryPoint
import org.springframework.security.web.authentication.logout.HttpStatusReturningLogoutSuccessHandler
import org.springframework.security.web.csrf.CsrfException
import org.springframework.security.web.savedrequest.NullRequestCache

@Configuration(proxyBeanMethods = false)
internal class SecurityConfiguration {
    @Bean
    fun securityFilterChain(
        http: HttpSecurity,
        oidcUsers: AppOidcUserService,
        settings: IdentityProperties,
    ): SecurityFilterChain {
        http {
            authorizeHttpRequests {
                authorize("/error", permitAll)
                authorize("/actuator/health", permitAll)
                authorize("/api/auth/csrf", permitAll)
                authorize("/api/playback/streams/*", permitAll)
                authorize(anyRequest, authenticated)
            }
            // The web app is served from the same origin; it owns "/" and starts sign-in at
            // /oauth2/authorization/google. The callback is /login/oauth2/code/google.
            oauth2Login {
                loginPage = settings.loginPage
                defaultSuccessUrl(settings.loginSuccessUrl, true)
                failureUrl = settings.loginFailureUrl
                userInfoEndpoint {
                    oidcUserService = oidcUsers
                }
            }
            exceptionHandling {
                authenticationEntryPoint = HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)
                accessDeniedHandler = AccessDeniedHandler { _, response, error ->
                    if (error is CsrfException) {
                        response.setHeader("X-Vault-Csrf-Invalid", "1")
                    }
                    response.status = HttpStatus.FORBIDDEN.value()
                }
            }
            requestCache { requestCache = NullRequestCache() }
            logout { logoutSuccessHandler = HttpStatusReturningLogoutSuccessHandler(HttpStatus.NO_CONTENT) }
        }
        return http.build()
    }
}
