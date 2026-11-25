package vault.medialibrary.security

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpStatus
import org.springframework.security.authorization.AuthenticatedAuthorizationManager
import org.springframework.security.authorization.AuthorizationDecision
import org.springframework.security.authorization.AuthorizationManager
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.invoke
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.access.intercept.RequestAuthorizationContext
import org.springframework.security.web.authentication.HttpStatusEntryPoint
import org.springframework.security.web.authentication.logout.HttpStatusReturningLogoutSuccessHandler
import org.springframework.security.web.authentication.session.ChangeSessionIdAuthenticationStrategy
import org.springframework.security.web.authentication.session.CompositeSessionAuthenticationStrategy
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy
import org.springframework.security.web.context.HttpSessionSecurityContextRepository
import org.springframework.security.web.context.SecurityContextRepository
import org.springframework.security.web.csrf.CsrfAuthenticationStrategy
import org.springframework.security.web.csrf.CsrfTokenRepository
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository
import org.springframework.security.web.savedrequest.NullRequestCache

@Configuration(proxyBeanMethods = false)
class SecurityConfiguration {
    @Bean
    fun securityContextRepository(): SecurityContextRepository = HttpSessionSecurityContextRepository()

    @Bean
    fun csrfTokenRepository(): CsrfTokenRepository = HttpSessionCsrfTokenRepository()

    @Bean
    fun sessionAuthenticationStrategy(csrf: CsrfTokenRepository): SessionAuthenticationStrategy =
        CompositeSessionAuthenticationStrategy(
            listOf(ChangeSessionIdAuthenticationStrategy(), CsrfAuthenticationStrategy(csrf)),
        )

    @Bean
    fun securityFilterChain(
        http: HttpSecurity,
        contexts: SecurityContextRepository,
        tokens: CsrfTokenRepository,
        access: AccountAccessPolicy,
    ): SecurityFilterChain {
        val allowedAccount = AuthorizationManager<RequestAuthorizationContext> { authentication, _ ->
            val current = authentication.get()
            val principal = current?.principal as? AppPrincipal
            AuthorizationDecision(
                current?.isAuthenticated == true && principal != null && access.allows(principal.accountId),
            )
        }
        http {
            authorizeHttpRequests {
                authorize("/error", permitAll)
                authorize("/actuator/health", permitAll)
                authorize("/api/auth/csrf", permitAll)
                authorize("/api/auth/real-debrid/**", AuthenticatedAuthorizationManager.anonymous())
                authorize(anyRequest, allowedAccount)
            }
            csrf { csrfTokenRepository = tokens }
            securityContext { securityContextRepository = contexts }
            exceptionHandling { authenticationEntryPoint = HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED) }
            requestCache { requestCache = NullRequestCache() }
            logout { logoutSuccessHandler = HttpStatusReturningLogoutSuccessHandler(HttpStatus.NO_CONTENT) }
        }
        return http.build()
    }
}
