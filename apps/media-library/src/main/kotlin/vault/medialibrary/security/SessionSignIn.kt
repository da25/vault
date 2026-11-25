package vault.medialibrary.security

import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.AuthorityUtils
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy
import org.springframework.security.web.context.SecurityContextRepository
import org.springframework.stereotype.Component
import org.springframework.web.context.request.ServletWebRequest

/** Servlet-specific Spring Security integration for our controller-based device login. */
@Component
class SessionSignIn(
    private val contexts: SecurityContextRepository,
    private val sessions: SessionAuthenticationStrategy,
) {
    private val holder = SecurityContextHolder.getContextHolderStrategy()

    fun establish(principal: AppPrincipal, exchange: ServletWebRequest) {
        val request = exchange.request
        val response = requireNotNull(exchange.response)
        val authentication = UsernamePasswordAuthenticationToken.authenticated(
            principal,
            null,
            AuthorityUtils.NO_AUTHORITIES,
        )
        sessions.onAuthentication(authentication, request, response)
        val context = holder.createEmptyContext().apply { this.authentication = authentication }
        holder.context = context
        contexts.saveContext(context, request, response)
    }
}
