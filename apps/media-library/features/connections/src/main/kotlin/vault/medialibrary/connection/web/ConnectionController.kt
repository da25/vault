package vault.medialibrary.connection.web

import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import vault.medialibrary.connection.AccountDisconnectionService
import vault.medialibrary.connection.Connection
import vault.medialibrary.connection.LinkedAccountRepository
import vault.medialibrary.identity.AppPrincipal
import vault.medialibrary.web.Items
import java.util.UUID

@RestController
@RequestMapping("/api/connections", produces = [MediaType.APPLICATION_JSON_VALUE])
internal class ConnectionController(
    private val connections: LinkedAccountRepository,
    private val disconnections: AccountDisconnectionService,
) {
    @GetMapping
    fun listConnections(
        @AuthenticationPrincipal
        principal: AppPrincipal,
    ): Items<Connection> = Items(connections.listSummaries(principal.userId))

    @GetMapping("/{id}")
    fun getConnection(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @PathVariable
        id: UUID,
    ): Connection = connections.summary(principal.userId, id)

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun deleteConnection(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @PathVariable
        id: UUID,
    ) {
        disconnections.disconnect(principal.userId, id)
    }
}
