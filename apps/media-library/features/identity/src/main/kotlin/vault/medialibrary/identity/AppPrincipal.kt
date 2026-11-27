package vault.medialibrary.identity

import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser
import org.springframework.security.oauth2.core.oidc.user.OidcUser
import java.util.UUID

/** An OIDC-authenticated session bound to its local app user. Persisted in the HTTP session. */
class AppPrincipal(
    val userId: UUID,
    oidcUser: OidcUser,
) : DefaultOidcUser(oidcUser.authorities, oidcUser.idToken, oidcUser.userInfo) {
    override fun getName(): String = userId.toString()

    private companion object {
        private const val serialVersionUID = 1L
    }
}
