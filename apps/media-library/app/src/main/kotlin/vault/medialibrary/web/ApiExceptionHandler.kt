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
import vault.medialibrary.DomainException
import vault.medialibrary.provider.DebridProviderFailure

@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
class ApiExceptionHandler {
    @ExceptionHandler(DomainException::class)
    fun domainFailure(error: DomainException): ResponseEntity<ProblemDetail> {
        val problem = ProblemDetail.forStatusAndDetail(error.status, error.message ?: "Request could not be completed")
        if (error.problemType != null) {
            problem.type = error.problemType
        }
        return ResponseEntity
            .status(error.status)
            .headers { headers ->
                if (error.retryAfterSeconds != null) {
                    headers.set(HttpHeaders.RETRY_AFTER, error.retryAfterSeconds.toString())
                }
            }.body(problem)
    }

    @ExceptionHandler(AccessDeniedException::class)
    fun accessDenied(error: AccessDeniedException): ResponseEntity<ProblemDetail> = ResponseEntity
        .status(HttpStatus.FORBIDDEN)
        .body(ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, error.message ?: "Access denied"))

    // Provider exceptions can contain credential-bearing URLs or response bodies.
    @ExceptionHandler(DebridProviderFailure::class, RestClientException::class)
    fun providerFailure(error: Exception): ResponseEntity<ProblemDetail> {
        val detail =
            if (error is RestClientException) {
                "Debrid provider request failed; retry shortly"
            } else {
                error.message ?: "Request could not be completed"
            }
        return ResponseEntity
            .status(HttpStatus.BAD_GATEWAY)
            .body(ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, detail))
    }
}
