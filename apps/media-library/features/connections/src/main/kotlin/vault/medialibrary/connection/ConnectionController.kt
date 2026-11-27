package vault.medialibrary.connection

import org.springframework.http.HttpStatus
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import vault.medialibrary.identity.AppPrincipal
import java.util.UUID

@RestController
class ConnectionController(private val connections: ConnectionRepository) {
    @GetMapping("/api/connections")
    fun list(
        @AuthenticationPrincipal
        principal: AppPrincipal,
    ): List<ConnectionSummary> = connections.findByUserId(principal.userId)

    @DeleteMapping("/api/connections/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun disconnect(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @PathVariable
        id: UUID,
    ) {
        connections.deleteOwned(principal.userId, id)
    }
}
