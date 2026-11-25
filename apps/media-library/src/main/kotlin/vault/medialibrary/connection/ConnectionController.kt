package vault.medialibrary.connection

import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.core.userdetails.User
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@RestController
class ConnectionController(private val connections: ConnectionRepository) {
    @GetMapping("/api/connections")
    fun list(@AuthenticationPrincipal principal: User): List<ConnectionSummary> =
        connections.findByUserId(UUID.fromString(principal.username))
}
