package vault.medialibrary.authorization

import io.swagger.v3.oas.annotations.headers.Header
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import vault.medialibrary.connection.ConnectionSummary
import vault.medialibrary.identity.AppPrincipal
import java.net.URI
import java.util.UUID

@RestController
@RequestMapping(ConnectionAuthorizationController.PATH)
class ConnectionAuthorizationController(private val authorization: DeviceAuthorizationService) {
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun start(
        @AuthenticationPrincipal
        principal: AppPrincipal,
    ): ResponseEntity<DeviceAuthorization> {
        val started = authorization.start(principal.userId)
        return ResponseEntity.created(URI.create("$PATH/${started.id}")).body(started)
    }

    @PostMapping("/{id}/complete")
    @ApiResponses(
        ApiResponse(
            responseCode = "200",
            description = "Connection linked",
            content = [Content(schema = Schema(implementation = ConnectionSummary::class))],
        ),
        ApiResponse(
            responseCode = "202",
            description = "Approval pending; poll again after Retry-After seconds",
            headers = [Header(name = HttpHeaders.RETRY_AFTER, schema = Schema(type = "integer"))],
            content = [Content()],
        ),
    )
    fun complete(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @PathVariable
        id: UUID,
    ): ResponseEntity<ConnectionSummary> = when (val result = authorization.complete(principal.userId, id)) {
        is DeviceAuthorizationCompletion.Pending -> {
            ResponseEntity
                .accepted()
                .header(HttpHeaders.RETRY_AFTER, result.retryAfter.toString())
                .build()
        }

        is DeviceAuthorizationCompletion.Completed -> {
            ResponseEntity.ok(result.connection)
        }
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun cancel(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @PathVariable
        id: UUID,
    ) {
        authorization.cancel(principal.userId, id)
    }

    companion object {
        const val PATH = "/api/connections/real-debrid/authorizations"
    }
}
