package vault.medialibrary.login

import jakarta.servlet.http.HttpSession
import org.springframework.http.ResponseEntity
import org.springframework.security.web.csrf.CsrfToken
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.bind.annotation.SessionAttribute
import org.springframework.web.context.request.ServletWebRequest
import vault.medialibrary.identity.AppUser
import vault.medialibrary.security.SessionSignIn
import java.util.UUID

@RestController
@RequestMapping("/api/auth")
class DeviceLoginController(private val login: DeviceLoginService, private val signIn: SessionSignIn) {
    @GetMapping("/csrf")
    fun csrf(token: CsrfToken): CsrfToken = token

    @PostMapping("/real-debrid/start")
    fun start(session: HttpSession): DeviceInstructions {
        val started = login.start(session.getAttribute(ATTEMPT) as UUID?)
        session.setAttribute(ATTEMPT, started.attemptId)
        return started.instructions
    }

    @DeleteMapping("/real-debrid")
    fun cancel(session: HttpSession): ResponseEntity<Void> {
        login.cancel(session.getAttribute(ATTEMPT) as UUID?)
        session.removeAttribute(ATTEMPT)
        return ResponseEntity.noContent().build()
    }

    @PostMapping("/real-debrid/complete")
    fun complete(
        @SessionAttribute(name = ATTEMPT, required = false) attemptId: UUID?,
        session: HttpSession,
        exchange: ServletWebRequest,
    ): ResponseEntity<AppUser> = when (val result = login.complete(attemptId)) {
        is LoginCompletion.Pending -> ResponseEntity.accepted().header(
            "Retry-After",
            result.retryAfter.toString(),
        ).build()

        is LoginCompletion.SignedIn -> {
            signIn.establish(result.principal, exchange)
            session.removeAttribute(ATTEMPT)
            ResponseEntity.ok(result.user)
        }
    }

    private companion object {
        const val ATTEMPT = "real-debrid-login"
    }
}
