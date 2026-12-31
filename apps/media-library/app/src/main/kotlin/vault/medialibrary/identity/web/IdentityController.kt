package vault.medialibrary.identity.web

import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException
import vault.medialibrary.identity.AppPrincipal
import vault.medialibrary.identity.AppUser
import vault.medialibrary.identity.UserRepository

@RestController
internal class IdentityController(private val users: UserRepository) {
    @GetMapping("/api/me", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun getCurrentUser(@AuthenticationPrincipal principal: AppPrincipal): AppUser = users.find(principal.userId)
        ?: throw ResponseStatusException(HttpStatus.FORBIDDEN)
}
