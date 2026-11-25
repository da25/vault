package vault.medialibrary.identity

import org.springframework.http.HttpStatus
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException
import vault.medialibrary.security.AppPrincipal

@RestController
class IdentityController(private val users: UserRepository) {

    @GetMapping("/api/me")
    fun currentUser(@AuthenticationPrincipal principal: AppPrincipal): AppUser = users.find(principal.userId)
        ?: throw ResponseStatusException(HttpStatus.FORBIDDEN)
}
