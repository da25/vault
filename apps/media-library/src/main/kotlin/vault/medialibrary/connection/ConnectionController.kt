package vault.medialibrary.connection

import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import vault.medialibrary.security.AppPrincipal

@RestController
class ConnectionController(private val connections: ConnectionRepository) {
    @GetMapping("/api/connections")
    fun list(@AuthenticationPrincipal principal: AppPrincipal): List<ConnectionSummary> =
        connections.findByUserId(principal.userId)
}
