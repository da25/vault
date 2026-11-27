package vault.medialibrary.security

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpStatus
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.invoke
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.authentication.HttpStatusEntryPoint
import org.springframework.security.web.authentication.logout.HttpStatusReturningLogoutSuccessHandler
import org.springframework.security.web.csrf.CsrfTokenRepository
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository
import org.springframework.security.web.savedrequest.NullRequestCache

@Configuration(proxyBeanMethods = false)
class SecurityConfiguration {
    @Bean
    fun csrfTokenRepository(): CsrfTokenRepository = HttpSessionCsrfTokenRepository()

    @Bean
    fun securityFilterChain(
        http: HttpSecurity,
        tokens: CsrfTokenRepository,
        oidcUsers: AppOidcUserService,
        settings: IdentitySettings,
    ): SecurityFilterChain {
        http {
            authorizeHttpRequests {
                authorize("/error", permitAll)
                authorize("/actuator/health", permitAll)
                authorize("/api/auth/csrf", permitAll)
                authorize("/api/playback/playlists/*", permitAll)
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
            csrf { csrfTokenRepository = tokens }
            exceptionHandling { authenticationEntryPoint = HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED) }
            requestCache { requestCache = NullRequestCache() }
            logout { logoutSuccessHandler = HttpStatusReturningLogoutSuccessHandler(HttpStatus.NO_CONTENT) }
        }
        return http.build()
    }
}
