package vault.medialibrary.realdebrid

import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.http.HttpStatus
import org.springframework.http.ProblemDetail
import org.springframework.security.access.AccessDeniedException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.client.RestClientException

@RestControllerAdvice(assignableTypes = [DeviceLoginController::class])
@Order(Ordered.HIGHEST_PRECEDENCE)
class LoginExceptionHandler {
    // Provider exceptions can contain credential-bearing URLs or response bodies.
    @ExceptionHandler(LoginExpired::class, LoginConflict::class, ProviderFailure::class,
        RestClientException::class, AccessDeniedException::class)
    fun loginFailure(error: Exception): ProblemDetail {
        val status = when (error) {
            is LoginExpired -> HttpStatus.GONE
            is LoginConflict -> HttpStatus.CONFLICT
            is AccessDeniedException -> HttpStatus.FORBIDDEN
            else -> HttpStatus.BAD_GATEWAY
        }
        val detail = if (error is RestClientException) "Real-Debrid request failed; retry or start a new login"
            else requireNotNull(error.message)
        return ProblemDetail.forStatusAndDetail(status, detail)
    }
}
