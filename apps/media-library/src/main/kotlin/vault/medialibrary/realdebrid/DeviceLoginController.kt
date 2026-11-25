package vault.medialibrary.realdebrid

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.core.userdetails.User
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy
import org.springframework.security.web.context.SecurityContextRepository
import org.springframework.security.web.csrf.CsrfToken
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException
import vault.medialibrary.identity.AppUser
import vault.medialibrary.identity.UserRepository
import java.net.URI
import java.time.Instant
import java.util.UUID

// All operations are bound to the browser's session and protected by Spring CSRF.
@RestController
@RequestMapping("/api/auth")
class DeviceLoginController(
    private val provider: RealDebridClient,
    private val attempts: DeviceLoginRepository,
    private val codec: LoginStateCodec,
    private val settings: RealDebridSettings,
    private val users: UserRepository,
    private val contexts: SecurityContextRepository,
    private val sessions: SessionAuthenticationStrategy
) {
    data class DeviceRead(val userCode: String, val verificationUrl: URI, val expiresAt: Instant, val interval: Int)

    @GetMapping("/csrf")
    fun csrf(token: CsrfToken): CsrfToken = token

    @PostMapping("/real-debrid/start")
    fun start(request: HttpServletRequest): DeviceRead {
        val session = request.getSession(true)
        val existing = (session.getAttribute(ATTEMPT) as UUID?)?.let(attempts::find)
        val attempt = existing ?: attempts.create(provider.start()).also { session.setAttribute(ATTEMPT, it.id) }
        if (attempt.userId != null) throw ResponseStatusException(HttpStatus.CONFLICT, "Complete the existing login first")
        val state = codec.decode(requireNotNull(attempt.state), LoginState::class.java)
        return DeviceRead(state.device.userCode, state.device.verificationUrl, attempt.expiresAt, attempt.interval)
    }

    @DeleteMapping("/real-debrid")
    fun cancel(request: HttpServletRequest): ResponseEntity<Void> {
        request.getSession(false)?.let { session ->
            (session.getAttribute(ATTEMPT) as UUID?)?.let(attempts::cancel)
            session.removeAttribute(ATTEMPT)
        }
        return ResponseEntity.noContent().build()
    }

    @PostMapping("/real-debrid/complete")
    fun complete(request: HttpServletRequest, response: HttpServletResponse): ResponseEntity<*> {
        val id = request.getSession(false)?.getAttribute(ATTEMPT) as UUID?
            ?: throw ResponseStatusException(HttpStatus.GONE, "Start a Real-Debrid login first")
        val saved = attempts.find(id) ?: throw ResponseStatusException(HttpStatus.GONE, "Login expired; start again")
        if (saved.userId != null) return signIn(saved.userId, request, response)
        val attempt = attempts.claim(id) ?: return pending(saved.interval)
        try {
            var state = codec.decode(requireNotNull(attempt.state), LoginState::class.java)
            if (state.credentials == null) {
                val credentials = provider.credentials(state.device.deviceCode) ?: return pending(attempt.interval)
                state = LoginState(state.device, credentials)
                attempts.checkpoint(attempt, state)
            }
            if (state.tokens == null) {
                val tokens = provider.tokens(requireNotNull(state.credentials), state.device.deviceCode)
                state = LoginState(state.device, state.credentials, tokens, Instant.now().plusSeconds(tokens.expiresIn))
                attempts.checkpoint(attempt, state)
            }
            if (!requireNotNull(state.tokensExpireAt).isAfter(Instant.now())) {
                throw ResponseStatusException(HttpStatus.GONE, "Login token expired; cancel this attempt and start again")
            }
            val user = provider.user(requireNotNull(state.tokens).accessToken)
            requireAllowed(user.id)
            return signIn(attempts.complete(attempt, user, state).id, request, response)
        } finally {
            attempts.release(attempt)
        }
    }

    private fun pending(interval: Int): ResponseEntity<Void> = ResponseEntity.accepted().header("Retry-After", interval.toString()).build()

    private fun signIn(userId: UUID, request: HttpServletRequest, response: HttpServletResponse): ResponseEntity<AppUser> {
        val user = users.find(userId) ?: throw ResponseStatusException(HttpStatus.FORBIDDEN)
        val accountId = attempts.accountId(user.id)
        requireAllowed(accountId)
        val principal = User.withUsername(user.id.toString()).password("")
            .authorities("REAL_DEBRID_$accountId").build()
        val authentication = UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.authorities)
        sessions.onAuthentication(authentication, request, response)
        val context = SecurityContextHolder.createEmptyContext().apply { this.authentication = authentication }
        SecurityContextHolder.setContext(context)
        contexts.saveContext(context, request, response)
        request.session.removeAttribute(ATTEMPT)
        return ResponseEntity.ok(user)
    }

    private fun requireAllowed(accountId: Long) {
        if (accountId !in settings.allowedAccountIds) {
            throw ResponseStatusException(HttpStatus.FORBIDDEN,
                "Real-Debrid account $accountId is not in the operator's allowlist")
        }
    }

    companion object {
        private const val ATTEMPT = "real-debrid-login"
    }
}
