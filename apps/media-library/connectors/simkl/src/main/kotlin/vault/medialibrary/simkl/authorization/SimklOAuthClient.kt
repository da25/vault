package vault.medialibrary.simkl.authorization

import com.nimbusds.oauth2.sdk.AccessTokenResponse
import com.nimbusds.oauth2.sdk.OAuth2Error
import com.nimbusds.oauth2.sdk.RefreshTokenGrant
import com.nimbusds.oauth2.sdk.Scope
import com.nimbusds.oauth2.sdk.TokenRequest
import com.nimbusds.oauth2.sdk.TokenResponse
import com.nimbusds.oauth2.sdk.TokenRevocationRequest
import com.nimbusds.oauth2.sdk.`as`.AuthorizationServerMetadata
import com.nimbusds.oauth2.sdk.device.DeviceAuthorizationGrantError
import com.nimbusds.oauth2.sdk.device.DeviceAuthorizationRequest
import com.nimbusds.oauth2.sdk.device.DeviceAuthorizationResponse
import com.nimbusds.oauth2.sdk.device.DeviceCode
import com.nimbusds.oauth2.sdk.device.DeviceCodeGrant
import com.nimbusds.oauth2.sdk.http.HTTPRequest
import com.nimbusds.oauth2.sdk.id.ClientID
import com.nimbusds.oauth2.sdk.id.Issuer
import com.nimbusds.oauth2.sdk.token.RefreshToken
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.http.HttpHeaders
import org.springframework.stereotype.Service
import org.springframework.web.util.UriComponentsBuilder
import vault.medialibrary.http.requireHttpBaseUri
import vault.medialibrary.simkl.SimklOAuthRejectedException
import vault.medialibrary.simkl.SimklProperties
import vault.medialibrary.simkl.SimklUpstreamException
import java.io.IOException
import java.net.URI

private val logger = KotlinLogging.logger {}

private const val DEFAULT_ACCESS_TOKEN_TTL_SECONDS = 604_800L
private const val DEFAULT_DEVICE_EXPIRES_SECONDS = 900L
private const val DEFAULT_POLL_INTERVAL_SECONDS = 5
private const val READ_SCOPE = "media:read"

/**
 * Standards-compliant Simkl AUTH V2 OAuth 2.0 client built on Nimbus `oauth2-oidc-sdk`:
 * - RFC 8414 discovery via `https://simkl.com/.well-known/oauth-authorization-server`
 * - RFC 8628 Device Authorization Grant (`DeviceAuthorizationRequest` + `DeviceCodeGrant`)
 * - RFC 6749 Refresh Token Grant (`RefreshTokenGrant`)
 * - RFC 7009 Token Revocation (`TokenRevocationRequest`)
 */
@Service
class SimklOAuthClient(private val settings: SimklProperties) {
    private val userAgent = "${settings.appName}/${settings.appVersion}"
    private val timeoutMs = settings.requestTimeout.toMillis().toInt()

    @Volatile
    private var cachedMetadata: AuthorizationServerMetadata? = null

    fun isConfigured(): Boolean = settings.configured

    fun clientId(): String = settings.clientId.trim()

    /** Starts an RFC 8628 Device / PIN authorization flow. */
    fun requestDeviceCode(): SimklDeviceCodeResponse = executeOAuth("device authorization") {
        val meta = metadata()
        val endpoint =
            meta.deviceAuthorizationEndpointURI
                ?: throw SimklUpstreamException("Simkl OAuth discovery missing device endpoint")
        val request =
            DeviceAuthorizationRequest
                .Builder(ClientID(clientId()))
                .endpointURI(endpoint)
                .scope(Scope.parse(settings.scope))
                .build()
        val parsed = DeviceAuthorizationResponse.parse(configure(request.toHTTPRequest()).send())
        if (!parsed.indicatesSuccess()) {
            val err = parsed.toErrorResponse().errorObject
            oauthFailure(err.code, err.httpStatusCode)
        }
        val success = parsed.toSuccessResponse()
        val verificationUriComplete =
            success.verificationURIComplete?.toString()
                ?: UriComponentsBuilder
                    .fromUri(success.verificationURI)
                    .queryParam("user_code", success.userCode.value)
                    .build()
                    .encode()
                    .toUriString()
        val approval = URI.create(verificationUriComplete)
        if (approval.scheme != "https" || approval.host == null || approval.userInfo != null ||
            success.userCode.value.isBlank() || success.deviceCode.value.isBlank()
        ) {
            throw SimklUpstreamException("Invalid Simkl device approval instructions")
        }
        SimklDeviceCodeResponse(
            deviceCode = success.deviceCode.value,
            userCode = success.userCode.value,
            verificationUriComplete = verificationUriComplete,
            expiresInSeconds = success.lifetime.takeIf { it > 0L } ?: DEFAULT_DEVICE_EXPIRES_SECONDS,
            intervalSeconds = success.interval.toInt().takeIf { it > 0 } ?: DEFAULT_POLL_INTERVAL_SECONDS,
        )
    }

    /** Polls the RFC 8628 token endpoint with `DeviceCodeGrant`. */
    fun pollDeviceToken(deviceCode: String): SimklDevicePollResult = executeOAuth("device token poll") {
        val meta = metadata()
        val request =
            TokenRequest
                .Builder(
                    meta.tokenEndpointURI,
                    ClientID(clientId()),
                    DeviceCodeGrant(DeviceCode(deviceCode)),
                ).build()
        val parsed = TokenResponse.parse(configure(request.toHTTPRequest()).send())
        if (parsed.indicatesSuccess()) {
            return@executeOAuth SimklDevicePollResult.Approved(toSimklTokenResponse(parsed.toSuccessResponse()))
        }
        val err = parsed.toErrorResponse().errorObject
        when (err.code) {
            DeviceAuthorizationGrantError.AUTHORIZATION_PENDING.code -> SimklDevicePollResult.Pending
            DeviceAuthorizationGrantError.SLOW_DOWN.code -> SimklDevicePollResult.SlowDown
            DeviceAuthorizationGrantError.EXPIRED_TOKEN.code -> SimklDevicePollResult.Expired
            OAuth2Error.ACCESS_DENIED.code -> SimklDevicePollResult.Denied
            else -> oauthFailure(err.code, err.httpStatusCode)
        }
    }

    /** Exchanges a sliding refresh token for a fresh 7-day access token (`RefreshTokenGrant`). */
    fun refreshToken(refreshToken: String): SimklTokenResponse = executeOAuth("token refresh") {
        val meta = metadata()
        val request =
            TokenRequest
                .Builder(
                    meta.tokenEndpointURI,
                    ClientID(clientId()),
                    RefreshTokenGrant(RefreshToken(refreshToken)),
                ).build()
        val parsed = TokenResponse.parse(configure(request.toHTTPRequest()).send())
        if (!parsed.indicatesSuccess()) {
            val err = parsed.toErrorResponse().errorObject
            if (err.code == OAuth2Error.INVALID_GRANT.code) {
                throw SimklOAuthRejectedException(
                    "Simkl refresh token was rejected (${err.httpStatusCode})",
                )
            }
            oauthFailure(err.code, err.httpStatusCode)
        }
        toSimklTokenResponse(parsed.toSuccessResponse(), fallbackRefreshToken = refreshToken)
    }

    /** Politely revokes a Simkl grant on disconnect (RFC 7009). Best-effort; ignores errors. */
    fun revokeToken(refreshToken: String) {
        try {
            val endpoint = metadata().revocationEndpointURI ?: return
            val request = TokenRevocationRequest(endpoint, ClientID(clientId()), RefreshToken(refreshToken))
            configure(request.toHTTPRequest()).send()
        } catch (ex: Exception) {
            logger.atDebug {
                message = "Simkl token revocation failed (ignored)"
                payload = mapOf("errorType" to ex.javaClass.simpleName)
            }
        }
    }

    private fun oauthFailure(code: String?, status: Int): Nothing {
        when (code) {
            "invalid_client", "invalid_scope", "unauthorized_client" ->
                throw SimklUpstreamException(
                    "Simkl application registration or scope is invalid. Contact the operator.",
                )

            "invalid_request", "unsupported_grant_type" ->
                throw SimklUpstreamException("Simkl rejected the OAuth request. Check the integration.")

            else -> throw SimklUpstreamException(
                "Simkl authorization failed",
                retryable = status >= 500 || code == "temporarily_unavailable",
            )
        }
    }

    private inline fun <T> executeOAuth(operation: String, block: () -> T): T = try {
        block()
    } catch (ex: SimklOAuthRejectedException) {
        throw ex
    } catch (ex: SimklUpstreamException) {
        throw ex
    } catch (ex: Exception) {
        logger.atWarn {
            message = "Simkl OAuth request failed"
            payload = mapOf("operation" to operation, "errorType" to ex.javaClass.simpleName)
        }
        throw SimklUpstreamException("Simkl OAuth request failed; retry shortly", retryable = ex is IOException)
    }

    private fun metadata(): AuthorizationServerMetadata {
        cachedMetadata?.let {
            return it
        }
        synchronized(this) {
            cachedMetadata?.let {
                return it
            }
            val resolved =
                AuthorizationServerMetadata.resolve(
                    Issuer(settings.issuer.toString()),
                    ::configure,
                )
            val device = resolved.deviceAuthorizationEndpointURI
                ?: throw SimklUpstreamException("Simkl discovery missing device endpoint")
            val token = resolved.tokenEndpointURI
                ?: throw SimklUpstreamException("Simkl discovery missing token endpoint")
            for (endpoint in listOfNotNull(device, token, resolved.revocationEndpointURI)) {
                requireHttpBaseUri(endpoint, "Simkl OAuth endpoint")
                require(endpoint.scheme == "https" || endpoint.host in setOf("localhost", "127.0.0.1", "[::1]"))
            }
            cachedMetadata = resolved
            return resolved
        }
    }

    private fun configure(httpRequest: HTTPRequest): HTTPRequest = httpRequest.apply {
        connectTimeout = timeoutMs
        readTimeout = timeoutMs
        followRedirects = false
        setHeader(HttpHeaders.USER_AGENT, userAgent)
    }

    private fun toSimklTokenResponse(
        response: AccessTokenResponse,
        fallbackRefreshToken: String? = null,
    ): SimklTokenResponse {
        val tokens = response.tokens
        val accessToken = tokens.accessToken.value.takeIf(String::isNotBlank)
            ?: throw SimklUpstreamException("Simkl token response missing access token")
        val refreshToken =
            tokens.refreshToken?.value?.takeIf(String::isNotBlank)
                ?: fallbackRefreshToken
                ?: throw SimklUpstreamException("Simkl token response missing refresh_token")
        val lifetime = tokens.accessToken.lifetime.takeIf { it > 0L } ?: DEFAULT_ACCESS_TOKEN_TTL_SECONDS
        val scope = tokens.accessToken.scope ?: Scope.parse(settings.scope)
        if (!scope.contains(READ_SCOPE)) {
            throw SimklUpstreamException("Simkl did not grant media read access")
        }
        return SimklTokenResponse(
            accessToken = accessToken,
            refreshToken = refreshToken,
            expiresInSeconds = lifetime,
            scope = scope.toString(),
        )
    }
}
