package vault.medialibrary.identity.web

import io.swagger.v3.oas.annotations.Parameter
import org.springframework.http.MediaType
import org.springframework.security.web.csrf.CsrfToken
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

internal class CsrfHeaders(
    val headerName: String,
    val token: String,
)

@RestController
internal class AuthController {
    @GetMapping("/api/auth/csrf", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun getCsrfToken(
        @Parameter(hidden = true)
        token: CsrfToken,
    ): CsrfHeaders = CsrfHeaders(token.headerName, token.token)
}
