package vault.medialibrary.web

import io.swagger.v3.oas.annotations.Parameter
import org.springframework.security.web.csrf.CsrfToken
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

@RestController
class AuthController {
    @GetMapping("/api/auth/csrf")
    fun csrf(
        @Parameter(hidden = true)
        token: CsrfToken,
    ): CsrfToken = token
}
