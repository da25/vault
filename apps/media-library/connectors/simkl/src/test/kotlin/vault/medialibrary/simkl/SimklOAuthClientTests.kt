package vault.medialibrary.simkl

import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.containing
import com.github.tomakehurst.wiremock.client.WireMock.equalTo
import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.client.WireMock.post
import com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo
import com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import vault.medialibrary.simkl.authorization.SimklDevicePollResult
import vault.medialibrary.simkl.authorization.SimklOAuthClient
import java.net.URI

class SimklOAuthClientTests {
    private lateinit var server: WireMockServer
    private lateinit var oauth: SimklOAuthClient

    @BeforeEach
    fun setUp() {
        server = WireMockServer(wireMockConfig().dynamicPort())
        server.start()
        val settings =
            SimklProperties(
                issuer = URI.create(server.baseUrl()),
                clientId = "test-client-id",
                appName = "vault-test",
                appVersion = "2.0",
            )
        oauth = SimklOAuthClient(settings)
    }

    @AfterEach
    fun tearDown() {
        server.stop()
    }

    private fun stubDiscovery() {
        val base = server.baseUrl()
        server.stubFor(
            get(urlEqualTo("/.well-known/oauth-authorization-server"))
                .withHeader("User-Agent", equalTo("vault-test/2.0"))
                .willReturn(
                    aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody(
                            """
                            {
                              "issuer": "$base",
                              "device_authorization_endpoint": "$base/oauth/device",
                              "token_endpoint": "$base/oauth/token",
                              "revocation_endpoint": "$base/oauth/revoke"
                            }
                            """.trimIndent(),
                        ),
                ),
        )
    }

    @Test
    fun `requestDeviceCode discovers endpoints and parses RFC 8628 response`() {
        stubDiscovery()
        server.stubFor(
            post(urlEqualTo("/oauth/device"))
                .withHeader("User-Agent", equalTo("vault-test/2.0"))
                .withRequestBody(containing("client_id=test-client-id"))
                .withRequestBody(containing("scope=media%3Aread"))
                .willReturn(
                    aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody(
                            """
                            {
                              "device_code": "dev-123",
                              "user_code": "ABCD-EFGH",
                              "verification_uri": "https://simkl.com/pin",
                              "verification_uri_complete": "https://simkl.com/pin?user_code=ABCD-EFGH",
                              "expires_in": 600,
                              "interval": 5
                            }
                            """.trimIndent(),
                        ),
                ),
        )

        val response = oauth.requestDeviceCode()
        assertThat(response.deviceCode).isEqualTo("dev-123")
        assertThat(response.userCode).isEqualTo("ABCD-EFGH")
        assertThat(response.verificationUriComplete).isEqualTo("https://simkl.com/pin?user_code=ABCD-EFGH")
        assertThat(response.expiresInSeconds).isEqualTo(600L)
        assertThat(response.intervalSeconds).isEqualTo(5)
    }

    @Test
    fun `pollDeviceToken maps pending, slow_down, expired, denied, and approved`() {
        stubDiscovery()

        val cases =
            listOf(
                "authorization_pending" to SimklDevicePollResult.Pending,
                "slow_down" to SimklDevicePollResult.SlowDown,
                "expired_token" to SimklDevicePollResult.Expired,
                "access_denied" to SimklDevicePollResult.Denied,
            )
        for ((code, expected) in cases) {
            server.stubFor(
                post(urlEqualTo("/oauth/token"))
                    .willReturn(
                        aResponse()
                            .withStatus(400)
                            .withHeader("Content-Type", "application/json")
                            .withBody("""{"error":"$code"}"""),
                    ),
            )
            assertThat(oauth.pollDeviceToken("dev-123")).isEqualTo(expected)
        }

        server.stubFor(
            post(urlEqualTo("/oauth/token"))
                .willReturn(
                    aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody(
                            """
                            {
                              "access_token": "acc-1",
                              "token_type": "Bearer",
                              "refresh_token": "ref-1",
                              "expires_in": 3600,
                              "scope": "media:read"
                            }
                            """.trimIndent(),
                        ),
                ),
        )
        val approved = oauth.pollDeviceToken("dev-123")
        assertThat(approved).isInstanceOf(SimklDevicePollResult.Approved::class.java)
        val tokens = (approved as SimklDevicePollResult.Approved).tokens
        assertThat(tokens.accessToken).isEqualTo("acc-1")
        assertThat(tokens.refreshToken).isEqualTo("ref-1")
        assertThat(tokens.expiresInSeconds).isEqualTo(3600L)
    }

    @Test
    fun `refreshToken preserves fallback refresh token and maps invalid_grant vs 500`() {
        stubDiscovery()
        server.stubFor(
            post(urlEqualTo("/oauth/token"))
                .willReturn(
                    aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""{"access_token":"acc-2","token_type":"Bearer","expires_in":7200}"""),
                ),
        )
        val refreshed = oauth.refreshToken("old-refresh")
        assertThat(refreshed.accessToken).isEqualTo("acc-2")
        assertThat(refreshed.refreshToken).isEqualTo("old-refresh")

        server.stubFor(
            post(urlEqualTo("/oauth/token"))
                .willReturn(
                    aResponse()
                        .withStatus(400)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""{"error":"invalid_grant"}"""),
                ),
        )
        assertThatThrownBy { oauth.refreshToken("old-refresh") }
            .isInstanceOf(SimklOAuthRejectedException::class.java)

        server.stubFor(
            post(urlEqualTo("/oauth/token"))
                .willReturn(aResponse().withStatus(500)),
        )
        assertThatThrownBy { oauth.refreshToken("old-refresh") }
            .isInstanceOf(SimklUpstreamException::class.java)
    }

    @Test
    fun `redirects are never followed on OAuth or discovery requests`() {
        server.stubFor(
            get(urlEqualTo("/.well-known/oauth-authorization-server"))
                .willReturn(
                    aResponse()
                        .withStatus(302)
                        .withHeader("Location", "${server.baseUrl()}/redirected"),
                ),
        )
        assertThatThrownBy { oauth.requestDeviceCode() }
            .isInstanceOf(SimklUpstreamException::class.java)
    }

    @Test
    fun `revokeToken is best-effort and swallows upstream errors`() {
        stubDiscovery()
        server.stubFor(
            post(urlEqualTo("/oauth/revoke"))
                .willReturn(aResponse().withStatus(500)),
        )
        oauth.revokeToken("ref-1")
        server.verify(postRequestedFor(urlEqualTo("/oauth/revoke")))
    }

    @Test
    fun `client and scope errors do not revoke the user grant`() {
        stubDiscovery()
        for (code in listOf("invalid_client", "invalid_scope")) {
            server.stubFor(
                post(urlEqualTo("/oauth/token")).willReturn(
                    aResponse()
                        .withStatus(400)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""{"error":"$code"}"""),
                ),
            )
            assertThatThrownBy { oauth.refreshToken("refresh") }
                .isInstanceOf(SimklUpstreamException::class.java)
                .hasMessageContaining("operator")
        }
    }

    @Test
    fun `initial grant must include refresh credentials`() {
        stubDiscovery()
        server.stubFor(
            post(urlEqualTo("/oauth/token")).willReturn(
                aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody("""{"access_token":"secret","token_type":"Bearer","expires_in":7200}"""),
            ),
        )
        assertThatThrownBy { oauth.pollDeviceToken("device") }
            .isInstanceOf(SimklUpstreamException::class.java)
            .hasMessageContaining("missing refresh_token")
            .hasMessageNotContaining("secret")
    }

    @Test
    fun `incomplete discovery fails before issuing a device code`() {
        val base = server.baseUrl()
        server.stubFor(
            get(urlEqualTo("/.well-known/oauth-authorization-server")).willReturn(
                aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody("""{"issuer":"$base","device_authorization_endpoint":"$base/oauth/device"}"""),
            ),
        )
        assertThatThrownBy { oauth.requestDeviceCode() }.isInstanceOf(SimklUpstreamException::class.java)
        server.verify(0, postRequestedFor(urlEqualTo("/oauth/device")))
    }

    @Test
    fun `invalid approval URI is never returned to the browser`() {
        stubDiscovery()
        server.stubFor(
            post(urlEqualTo("/oauth/device")).willReturn(
                aResponse().withStatus(200).withHeader("Content-Type", "application/json").withBody(
                    """
                {"device_code":"device","user_code":"ABC","verification_uri":"https://simkl.com/pin",
                 "verification_uri_complete":"file:///tmp/invalid","expires_in":900,"interval":5}
                    """.trimIndent(),
                ),
            ),
        )
        assertThatThrownBy { oauth.requestDeviceCode() }.isInstanceOf(SimklUpstreamException::class.java)
    }
}
