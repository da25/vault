package vault.medialibrary.realdebrid

import io.swagger.v3.oas.annotations.headers.Header
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import jakarta.validation.Valid
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import vault.medialibrary.identity.AppPrincipal
import vault.medialibrary.jooq.enums.ServiceProvider
import java.net.URI
import java.util.UUID

data class CreateConnectionAuthorizationRequest(
    val provider: ServiceProvider,
    val connectionId: UUID? = null,
)

@RestController
@RequestMapping(ConnectionAuthorizationController.PATH, produces = [MediaType.APPLICATION_JSON_VALUE])
class ConnectionAuthorizationController(private val authorization: DeviceAuthorizationService) {
    @PostMapping(consumes = [MediaType.APPLICATION_JSON_VALUE])
    @ResponseStatus(HttpStatus.CREATED)
    fun createConnectionAuthorization(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @Valid
        @RequestBody
        request: CreateConnectionAuthorizationRequest,
    ): ResponseEntity<ConnectionAuthorization> {
        val started =
            when (request.provider) {
                ServiceProvider.real_debrid -> authorization.start(principal.userId, request.connectionId)
            }
        return ResponseEntity.created(URI.create("$PATH/${started.id}")).body(started)
    }

    @GetMapping("/{id}")
    fun getConnectionAuthorization(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @PathVariable
        id: UUID,
    ): ConnectionAuthorization = authorization.get(principal.userId, id)

    @PostMapping("/{id}/complete")
    @ApiResponses(
        ApiResponse(
            responseCode = "200",
            description = "Authorization completed and connection linked",
            content = [
                Content(
                    mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = Schema(implementation = ConnectionAuthorization::class),
                ),
            ],
        ),
        ApiResponse(
            responseCode = "202",
            description = "Approval pending; poll again after Retry-After seconds",
            headers = [Header(name = HttpHeaders.RETRY_AFTER, schema = Schema(type = "integer"))],
            content = [
                Content(
                    mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = Schema(implementation = ConnectionAuthorization::class),
                ),
            ],
        ),
    )
    fun completeConnectionAuthorization(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @PathVariable
        id: UUID,
    ): ResponseEntity<ConnectionAuthorization> = when (val result = authorization.complete(principal.userId, id)) {
        is ConnectionAuthorization.Pending -> {
            ResponseEntity
                .accepted()
                .header(HttpHeaders.RETRY_AFTER, result.flow.pollIntervalSeconds.toString())
                .body(result)
        }

        is ConnectionAuthorization.Completed -> {
            ResponseEntity.ok(result)
        }
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun cancelConnectionAuthorization(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @PathVariable
        id: UUID,
    ) {
        authorization.cancel(principal.userId, id)
    }

    companion object {
        const val PATH = "/api/connection-authorizations"
    }
}
