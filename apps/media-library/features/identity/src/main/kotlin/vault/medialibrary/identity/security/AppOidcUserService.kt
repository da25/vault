package vault.medialibrary.identity.security

import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.core.OAuth2Error
import org.springframework.stereotype.Component
import vault.medialibrary.identity.AppPrincipal
import vault.medialibrary.identity.LoginIdentity
import vault.medialibrary.identity.UserRepository

private val logger = KotlinLogging.logger {}

/** Maps a verified OIDC identity (issuer + subject) to a local app user. */
@Component
class AppOidcUserService(private val users: UserRepository) : OidcUserService() {
    override fun loadUser(request: OidcUserRequest): AppPrincipal {
        // The provider user-info call completes before the local write transaction starts.
        val oidc = super.loadUser(request)
        val token = oidc.idToken
        val issuer = token.issuer?.toString()
        val subject = token.subject
        // A UserInfo verification flag applies only to its own address.
        val info = oidc.userInfo
        val email = token.email ?: info?.email
        val verified = token.email?.let { token.emailVerified }
            ?: (info?.email == email && info?.emailVerified == true)
        if (issuer.isNullOrBlank() || subject.isNullOrBlank() || email.isNullOrBlank() || !verified) {
            throw OAuth2AuthenticationException(
                OAuth2Error("unverified_email", "A verified identity with email address is required", null),
            )
        }
        val user = users.recordSignIn(LoginIdentity(issuer, subject), email, oidc.fullName)
        logger.atInfo {
            message = "App user signed in"
            payload = mapOf("userId" to user.id)
        }
        return AppPrincipal(user.id, oidc)
    }
}
