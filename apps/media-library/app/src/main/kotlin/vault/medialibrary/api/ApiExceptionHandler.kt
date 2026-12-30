package vault.medialibrary.api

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
import org.springframework.web.client.RestClientResponseException
import vault.medialibrary.connection.AccountLimitException
import vault.medialibrary.connection.AuthorizationNotFoundException
import vault.medialibrary.connection.ConnectionBusyException
import vault.medialibrary.connection.ConnectionNotFoundException
import vault.medialibrary.connection.ConnectionReauthorizationRequiredException
import vault.medialibrary.connection.ReconnectMismatchException
import vault.medialibrary.connection.UnsupportedProviderException
import vault.medialibrary.http.UpstreamServiceException
import vault.medialibrary.http.parseRetryAfterOrNull
import vault.medialibrary.http.toSecondsCeiling
import vault.medialibrary.integrations.simkl.SimklAuthorizationDeniedException
import vault.medialibrary.integrations.simkl.SimklDeviceSessionExpiredException
import vault.medialibrary.integrations.simkl.SimklNotConfiguredException
import vault.medialibrary.library.InventoryAccountNotFoundException
import vault.medialibrary.library.LibraryMovieNotFoundException
import vault.medialibrary.playback.PlaybackCopyNotFoundException
import vault.medialibrary.playback.PlaybackUnavailableException
import vault.medialibrary.playback.ticket.InvalidPlaybackTicketException
import vault.medialibrary.realdebrid.authorization.DeviceAuthorizationConflictException
import vault.medialibrary.realdebrid.authorization.DeviceAuthorizationExpiredException
import vault.medialibrary.simkl.SimklOAuthRejectedException
import vault.medialibrary.simkl.SimklRateLimitException
import vault.medialibrary.sync.execution.InvalidSyncCursorException
import vault.medialibrary.web.InvalidCursorException
import vault.medialibrary.web.apiProblem
import java.net.URI
import java.time.Clock

@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
class ApiExceptionHandler(private val clock: Clock) {
    @ExceptionHandler(InvalidPlaybackTicketException::class)
    fun expiredPlayback(error: InvalidPlaybackTicketException): ProblemDetail =
        problem(HttpStatus.GONE, error, "playback-link-invalid").apply {
            // Spring otherwise populates instance with the entire bearer URL.
            instance = URI.create("urn:media-library:playback")
        }

    @ExceptionHandler(PlaybackCopyNotFoundException::class)
    fun missingCopy(error: PlaybackCopyNotFoundException): ProblemDetail =
        problem(HttpStatus.NOT_FOUND, error, "playback-copy-unavailable")

    @ExceptionHandler(PlaybackUnavailableException::class)
    fun unavailablePlayback(error: PlaybackUnavailableException): ProblemDetail =
        problem(HttpStatus.CONFLICT, error, "playback-unavailable")

    @ExceptionHandler(
        ConnectionNotFoundException::class,
        LibraryMovieNotFoundException::class,
        InventoryAccountNotFoundException::class,
    )
    fun notFound(error: RuntimeException): ProblemDetail = problem(HttpStatus.NOT_FOUND, error, "resource-not-found")

    @ExceptionHandler(
        AuthorizationNotFoundException::class,
        DeviceAuthorizationExpiredException::class,
        SimklDeviceSessionExpiredException::class,
    )
    fun gone(error: RuntimeException): ProblemDetail = problem(HttpStatus.GONE, error, "authorization-expired")

    @ExceptionHandler(
        DeviceAuthorizationConflictException::class,
        AccountLimitException::class,
        ReconnectMismatchException::class,
    )
    fun conflict(error: RuntimeException): ProblemDetail = problem(
        HttpStatus.CONFLICT,
        error,
        when (error) {
            is AccountLimitException -> "account-limit"
            is ReconnectMismatchException -> "reconnect-mismatch"
            else -> "authorization-conflict"
        },
    )

    @ExceptionHandler(
        InvalidCursorException::class,
        InvalidSyncCursorException::class,
        UnsupportedProviderException::class,
    )
    fun badRequest(error: RuntimeException): ProblemDetail = problem(
        HttpStatus.BAD_REQUEST,
        error,
        if (error is UnsupportedProviderException) {
            "unsupported-provider"
        } else {
            "invalid-cursor"
        },
    )

    @ExceptionHandler(SimklNotConfiguredException::class)
    fun serviceUnavailable(error: RuntimeException): ProblemDetail =
        problem(HttpStatus.SERVICE_UNAVAILABLE, error, "provider-not-configured")

    @ExceptionHandler(SimklAuthorizationDeniedException::class)
    fun forbidden(error: RuntimeException): ProblemDetail = problem(HttpStatus.FORBIDDEN, error, "authorization-denied")

    @ExceptionHandler(SimklOAuthRejectedException::class)
    fun unauthorized(error: RuntimeException): ProblemDetail =
        problem(HttpStatus.UNAUTHORIZED, error, "provider-authorization-rejected")

    @ExceptionHandler(ConnectionBusyException::class)
    fun connectionBusy(error: ConnectionBusyException): ResponseEntity<ProblemDetail> = ResponseEntity
        .status(HttpStatus.CONFLICT)
        .header(HttpHeaders.RETRY_AFTER, "1")
        .body(problem(HttpStatus.CONFLICT, error, "connection-busy"))

    @ExceptionHandler(ConnectionReauthorizationRequiredException::class)
    fun reauthorize(error: ConnectionReauthorizationRequiredException): ProblemDetail =
        problem(HttpStatus.CONFLICT, error, "connection-reauthorization-required")

    @ExceptionHandler(SimklRateLimitException::class)
    fun rateLimited(error: SimklRateLimitException): ResponseEntity<ProblemDetail> = throttled(error.retryAfterSeconds)

    private fun throttled(delaySeconds: Long?): ResponseEntity<ProblemDetail> = ResponseEntity
        .status(HttpStatus.TOO_MANY_REQUESTS)
        .headers { headers -> delaySeconds?.let { headers[HttpHeaders.RETRY_AFTER] = it.toString() } }
        .body(apiProblem(HttpStatus.TOO_MANY_REQUESTS, "provider-rate-limited", "Provider rate limit reached"))

    private fun problem(status: HttpStatus, error: RuntimeException, type: String): ProblemDetail =
        apiProblem(status, type, error.message ?: "Request could not be completed")

    @ExceptionHandler(AccessDeniedException::class)
    fun accessDenied(): ProblemDetail = apiProblem(HttpStatus.FORBIDDEN, "access-denied", "Access denied")

    // Only forward a parsed delay. The original URL, headers and response body can contain credentials.
    @ExceptionHandler(RestClientResponseException::class)
    fun providerResponse(error: RestClientResponseException): ResponseEntity<ProblemDetail> {
        val delay = error.responseHeaders
            ?.getFirst(HttpHeaders.RETRY_AFTER)
            ?.let { parseRetryAfterOrNull(it, clock) }
            ?.toSecondsCeiling()
        if (error.statusCode.value() == HttpStatus.TOO_MANY_REQUESTS.value()) {
            return throttled(delay)
        }
        return ResponseEntity
            .status(HttpStatus.BAD_GATEWAY)
            .headers { headers ->
                if (error.statusCode.is5xxServerError && delay != null) {
                    headers[HttpHeaders.RETRY_AFTER] = delay.toString()
                }
            }.body(providerFailure(error))
    }

    @ExceptionHandler(UpstreamServiceException::class, RestClientException::class)
    fun providerFailure(error: RuntimeException): ProblemDetail {
        val detail = if (error is UpstreamServiceException) {
            error.message ?: "Request could not be completed"
        } else {
            "Provider request failed. Retry shortly."
        }
        return apiProblem(HttpStatus.BAD_GATEWAY, "provider-unavailable", detail)
    }
}
