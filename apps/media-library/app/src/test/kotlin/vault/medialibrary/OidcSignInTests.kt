package vault.medialibrary

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.jdbc.core.queryForObject
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest
import org.springframework.security.oauth2.client.registration.ClientRegistration
import org.springframework.security.oauth2.core.AuthorizationGrantType
import org.springframework.security.oauth2.core.OAuth2AccessToken
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.core.oidc.OidcIdToken
import org.springframework.security.oauth2.core.user.DefaultOAuth2User
import vault.medialibrary.identity.security.AppOidcUserService
import java.time.Instant
import kotlin.test.assertFailsWith

internal class OidcSignInTests : ApplicationIntegrationTest() {
    private val registration = ClientRegistration
        .withRegistrationId("test")
        .clientId("test")
        .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
        .authorizationUri("https://issuer.invalid/authorize")
        .tokenUri("https://issuer.invalid/token")
        .redirectUri("https://client.invalid/callback")
        .userInfoUri("https://issuer.invalid/userinfo")
        .userNameAttributeName("sub")
        .scope("openid", "email")
        .build()

    private fun signIn(claims: Map<String, Any>) = AppOidcUserService(users).run {
        val now = Instant.now()
        val token = OidcIdToken(
            "synthetic",
            now,
            now.plusSeconds(60),
            mapOf("iss" to "https://issuer.invalid", "sub" to "alice") + claims,
        )
        val access = OAuth2AccessToken(
            OAuth2AccessToken.TokenType.BEARER,
            "synthetic",
            now,
            now.plusSeconds(60),
            registration.scopes,
        )
        setOauth2UserService {
            DefaultOAuth2User(
                emptyList(),
                mapOf("sub" to "alice", "email" to "alice@example.invalid", "email_verified" to true),
                "sub",
            )
        }
        loadUser(OidcUserRequest(registration, access, token))
    }

    @Test
    fun `verified UserInfo and ID token claims resolve the same local principal`() {
        val first = signIn(emptyMap())
        val second = signIn(mapOf("email" to "updated@example.invalid", "email_verified" to true))
        assertThat(second.name).isEqualTo(first.userId.toString())
        assertThat(users.find(first.userId)?.email).isEqualTo("updated@example.invalid")
    }

    @Test
    fun `verification cannot cross addresses or override an explicit rejection`() {
        assertFailsWith<OAuth2AuthenticationException> { signIn(mapOf("email" to "other@example.invalid")) }
        assertFailsWith<OAuth2AuthenticationException> {
            signIn(mapOf("email" to "alice@example.invalid", "email_verified" to false))
        }
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM app_user")).isZero()
    }
}
