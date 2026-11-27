package vault.medialibrary.web

import org.springframework.security.web.csrf.CsrfToken
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

@RestController
class AuthController {
    @GetMapping("/api/auth/csrf")
    fun csrf(token: CsrfToken): CsrfToken = token
}
