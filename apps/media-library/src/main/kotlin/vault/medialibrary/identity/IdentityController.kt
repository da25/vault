package vault.medialibrary.identity

import org.springframework.http.HttpStatus
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.core.userdetails.User
import java.util.UUID
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException

@RestController
class IdentityController(private val users: UserRepository) {

    @GetMapping("/api/me")
    fun currentUser(@AuthenticationPrincipal principal: User): AppUser =
        users.find(UUID.fromString(principal.username))
            ?: throw ResponseStatusException(HttpStatus.FORBIDDEN)
}
