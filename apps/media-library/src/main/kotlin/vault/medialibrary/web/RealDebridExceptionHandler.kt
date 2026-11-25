package vault.medialibrary.web

import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ProblemDetail
import org.springframework.http.ResponseEntity
import org.springframework.security.access.AccessDeniedException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.client.RestClientException
import vault.medialibrary.connection.ConnectionBusy
import vault.medialibrary.connection.ConnectionController
import vault.medialibrary.connection.ConnectionNotFound
import vault.medialibrary.connection.ConnectionReauthorizationRequired
import vault.medialibrary.login.DeviceLoginController
import vault.medialibrary.login.LoginConflict
import vault.medialibrary.login.LoginExpired
import vault.medialibrary.provider.realdebrid.ProviderFailure
import java.net.URI

@RestControllerAdvice(assignableTypes = [DeviceLoginController::class, ConnectionController::class])
@Order(Ordered.HIGHEST_PRECEDENCE)
class RealDebridExceptionHandler {
    // Provider exceptions can contain credential-bearing URLs or response bodies.
    @ExceptionHandler(
        LoginExpired::class,
        LoginConflict::class,
        ProviderFailure::class,
        RestClientException::class,
        AccessDeniedException::class,
        ConnectionNotFound::class,
        ConnectionBusy::class,
        ConnectionReauthorizationRequired::class,
    )
    fun failure(error: Exception): ResponseEntity<ProblemDetail> {
        val status = when (error) {
            is LoginExpired -> HttpStatus.GONE
            is LoginConflict -> HttpStatus.CONFLICT
            is AccessDeniedException -> HttpStatus.FORBIDDEN
            is ConnectionNotFound -> HttpStatus.NOT_FOUND
            is ConnectionBusy, is ConnectionReauthorizationRequired -> HttpStatus.CONFLICT
            else -> HttpStatus.BAD_GATEWAY
        }
        val detail = if (error is RestClientException) {
            "Real-Debrid request failed; retry or start a new login"
        } else {
            error.message ?: "Request could not be completed"
        }
        val problem = ProblemDetail.forStatusAndDetail(status, detail)
        when (error) {
            is ConnectionBusy -> problem.type = URI("urn:media-library:connection-busy")

            is ConnectionReauthorizationRequired ->
                problem.type =
                    URI("urn:media-library:connection-reauthorization-required")
        }
        return ResponseEntity.status(status).headers { headers ->
            if (error is ConnectionBusy) headers.set(HttpHeaders.RETRY_AFTER, "1")
        }.body(problem)
    }
}
