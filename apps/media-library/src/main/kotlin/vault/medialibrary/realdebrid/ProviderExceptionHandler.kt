package vault.medialibrary.realdebrid

import org.springframework.http.HttpStatus
import org.springframework.http.ProblemDetail
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.client.RestClientException

@RestControllerAdvice(assignableTypes = [DeviceLoginController::class])
class ProviderExceptionHandler {
    // Provider exceptions can contain credential-bearing URLs or response bodies.
    @ExceptionHandler(RestClientException::class)
    fun providerUnavailable(): ProblemDetail =
        ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, "Real-Debrid request failed; retry or start a new login")
}
