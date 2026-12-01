package vault.medialibrary.identity

import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.core.OAuth2Error
import org.springframework.security.oauth2.core.oidc.user.OidcUser
import org.springframework.stereotype.Component
import vault.medialibrary.identity.AppPrincipal
import vault.medialibrary.identity.UserRepository

private val logger = KotlinLogging.logger {}

/** Maps a verified OIDC identity (issuer + subject) to a local app user. */
@Component
class AppOidcUserService(private val users: UserRepository) : OAuth2UserService<OidcUserRequest, OidcUser> {
    private val delegate = OidcUserService()

    override fun loadUser(request: OidcUserRequest): OidcUser {
        // The provider user-info call completes before the local write transaction starts.
        val oidc = delegate.loadUser(request)
        val issuer = oidc.issuer?.toString()
        val subject = oidc.subject
        val email = oidc.email
        if (issuer.isNullOrBlank() || subject.isNullOrBlank() || email.isNullOrBlank() || oidc.emailVerified != true) {
            throw OAuth2AuthenticationException(
                OAuth2Error("unverified_email", "A verified identity with email address is required", null),
            )
        }
        val user = users.upsert(issuer, subject, email, oidc.fullName)
        logger.atInfo {
            message = "App user signed in"
            payload = mapOf("userId" to user.id)
        }
        return AppPrincipal(user.id, oidc)
    }
}
