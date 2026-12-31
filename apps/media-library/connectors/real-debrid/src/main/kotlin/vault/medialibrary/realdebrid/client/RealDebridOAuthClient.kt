package vault.medialibrary.realdebrid.client

import jakarta.validation.Validator
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType.APPLICATION_FORM_URLENCODED
import org.springframework.stereotype.Component
import org.springframework.util.LinkedMultiValueMap
import org.springframework.web.client.RestClient
import org.springframework.web.client.body

private const val HTTPS_SCHEME = "https"
private const val PARAM_CLIENT_ID = "client_id"
private const val DEVICE_GRANT_TYPE = "http://oauth.net/grant_type/device/1.0"
private const val BEARER_TOKEN_TYPE = "Bearer"
private val ALLOWED_VERIFICATION_HOSTS = setOf("real-debrid.com", "www.real-debrid.com")
private val AUTH_REJECTED_STATUSES = setOf(400, 401, 403)

@Component
class RealDebridOAuthClient(
    settings: RealDebridProperties,
    builder: RestClient.Builder,
    private val validator: Validator,
    pacing: RealDebridRequestPacing,
) {
    private val oauth =
        builder
            .clone()
            .baseUrl(settings.oauthUrl.toString())
            .requestInterceptor(pacing)
            .build()
    private val clientId = settings.clientId

    fun start(): DeviceCode {
        val device =
            validator.checked(
                oauth
                    .get()
                    .uri {
                        it
                            .path("device/code")
                            .queryParam(PARAM_CLIENT_ID, clientId)
                            .queryParam("new_credentials", "yes")
                            .build()
                    }.retrieve()
                    .body<DeviceCode>(),
            )
        if (device.verificationUrl.scheme != HTTPS_SCHEME ||
            device.verificationUrl.host !in ALLOWED_VERIFICATION_HOSTS
        ) {
            throw RealDebridException("Invalid Real-Debrid verification URL")
        }
        return device
    }

    fun credentials(code: String): DeviceCredentials? = oauth
        .get()
        .uri {
            it
                .path("device/credentials")
                .queryParam(PARAM_CLIENT_ID, clientId)
                .queryParam("code", code)
                .build()
        }.exchange { _, response ->
            // Real-Debrid returns 403 while device approval is pending.
            if (response.statusCode.value() == HttpStatus.FORBIDDEN.value()) {
                null
            } else if (response.statusCode == HttpStatus.TOO_MANY_REQUESTS || response.statusCode.is5xxServerError) {
                throw response.createException()
            } else if (!response.statusCode.is2xxSuccessful) {
                throw RealDebridException("Real-Debrid authorization failed; start again")
            } else {
                validator.checked(response.bodyTo(DeviceCredentials::class.java))
            }
        }

    fun authorize(credentials: DeviceCredentials, deviceCode: String): RealDebridTokens =
        exchangeToken(credentials, deviceCode)

    // Real-Debrid refresh uses its device grant with the refresh token in `code`.
    fun refresh(credentials: DeviceCredentials, refreshToken: String): RealDebridTokens =
        exchangeToken(credentials, refreshToken)

    private fun exchangeToken(credentials: DeviceCredentials, code: String): RealDebridTokens {
        val form =
            LinkedMultiValueMap<String, String>().apply {
                add(PARAM_CLIENT_ID, credentials.clientId)
                add("client_secret", credentials.clientSecret)
                add("code", code)
                add("grant_type", DEVICE_GRANT_TYPE)
            }
        return validator
            .checked(
                oauth
                    .post()
                    .uri("token")
                    .contentType(APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .onStatus({ it.value() in AUTH_REJECTED_STATUSES }) { _, _ ->
                        throw RealDebridAuthorizationException()
                    }.body<RealDebridTokens>(),
            ).also {
                if (!it.tokenType.equals(BEARER_TOKEN_TYPE, ignoreCase = true)) {
                    throw RealDebridException("Unsupported Real-Debrid token type")
                }
            }
    }
}
