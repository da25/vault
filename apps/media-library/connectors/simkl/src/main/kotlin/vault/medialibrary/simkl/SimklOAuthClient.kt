package vault.medialibrary.simkl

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

private val logger = KotlinLogging.logger {}

private const val DEFAULT_ACCESS_TOKEN_TTL_SECONDS = 604_800L
private const val DEFAULT_DEVICE_EXPIRES_SECONDS = 900L
private const val DEFAULT_POLL_INTERVAL_SECONDS = 5
private const val HTTP_BAD_REQUEST = 400
private const val HTTP_UNAUTHORIZED = 401

/**
 * Standards-compliant Simkl AUTH V2 OAuth 2.0 client built on Nimbus `oauth2-oidc-sdk`:
 * - RFC 8414 discovery via `https://simkl.com/.well-known/oauth-authorization-server`
 * - RFC 8628 Device Authorization Grant (`DeviceAuthorizationRequest` + `DeviceCodeGrant`)
 * - RFC 6749 Refresh Token Grant (`RefreshTokenGrant`)
 * - RFC 7009 Token Revocation (`TokenRevocationRequest`)
 */
@Service
class SimklOAuthClient(private val settings: SimklSettings) {
    private val userAgent = "${settings.appName}/${settings.appVersion}"
    private val timeoutMs = settings.requestTimeout.toMillis().toInt()

    @Volatile
    private var cachedMetadata: AuthorizationServerMetadata? = null

    fun isConfigured(): Boolean = settings.clientId.isNotBlank()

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
            throw SimklUpstreamException("Simkl device authorization failed (${err.code ?: err.httpStatusCode})")
        }
        val success = parsed.toSuccessResponse()
        val verificationUriComplete =
            success.verificationURIComplete?.toString()
                ?: "${success.verificationURI}?user_code=${success.userCode.value}"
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
            else -> throw SimklUpstreamException("Simkl device poll failed (${err.code ?: err.httpStatusCode})")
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
            val rejected =
                err.code == OAuth2Error.INVALID_GRANT.code ||
                    err.httpStatusCode == HTTP_BAD_REQUEST ||
                    err.httpStatusCode == HTTP_UNAUTHORIZED
            if (rejected) {
                throw SimklOAuthRejectedException(
                    "Simkl refresh token was rejected (${err.code ?: err.httpStatusCode})",
                )
            }
            throw SimklUpstreamException("Simkl token refresh failed (${err.code ?: err.httpStatusCode})")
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
        throw SimklUpstreamException("Simkl OAuth request failed; retry shortly", ex)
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
            cachedMetadata = resolved
            logger.atInfo {
                message = "Resolved Simkl OAuth 2.0 metadata"
                payload =
                    mapOf(
                        "issuer" to settings.issuer.toString(),
                        "deviceEndpoint" to resolved.deviceAuthorizationEndpointURI?.toString(),
                        "tokenEndpoint" to resolved.tokenEndpointURI?.toString(),
                    )
            }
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
        val accessToken = tokens.accessToken.value
        val refreshToken =
            tokens.refreshToken?.value
                ?: fallbackRefreshToken
                ?: throw SimklUpstreamException("Simkl token response missing refresh_token")
        val lifetime = tokens.accessToken.lifetime.takeIf { it > 0L } ?: DEFAULT_ACCESS_TOKEN_TTL_SECONDS
        val scope = tokens.accessToken.scope?.toString() ?: settings.scope
        return SimklTokenResponse(
            accessToken = accessToken,
            refreshToken = refreshToken,
            expiresInSeconds = lifetime,
            scope = scope,
        )
    }
}
