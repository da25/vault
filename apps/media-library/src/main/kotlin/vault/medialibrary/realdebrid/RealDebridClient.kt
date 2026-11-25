package vault.medialibrary.realdebrid

import com.fasterxml.jackson.annotation.JsonProperty
import jakarta.validation.Validator
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Positive
import org.springframework.http.HttpStatus
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.util.LinkedMultiValueMap
import org.springframework.web.client.RestClient
import org.springframework.web.client.body
import org.springframework.web.server.ResponseStatusException
import java.net.URI
import java.net.http.HttpClient
import java.time.Duration

// Secret-bearing wire objects deliberately do not generate toString().
class DeviceCode(
    @param:JsonProperty("device_code") @get:NotBlank val deviceCode: String,
    @param:JsonProperty("user_code") @get:NotBlank val userCode: String,
    @param:JsonProperty("verification_url") val verificationUrl: URI,
    @param:JsonProperty("expires_in") @get:Positive @get:Max(3600) val expiresIn: Long,
    @get:Positive @get:Max(60) val interval: Int
)

class DeviceCredentials(
    @param:JsonProperty("client_id") @get:NotBlank val clientId: String,
    @param:JsonProperty("client_secret") @get:NotBlank val clientSecret: String
)

class Tokens(
    @param:JsonProperty("access_token") @get:NotBlank val accessToken: String,
    @param:JsonProperty("refresh_token") @get:NotBlank val refreshToken: String,
    @param:JsonProperty("expires_in") @get:Positive val expiresIn: Long,
    @param:JsonProperty("token_type") val tokenType: String
)

class RealDebridUser(@get:Positive val id: Long, @get:NotBlank val username: String, @get:NotBlank val email: String)

@Component
class RealDebridClient(settings: RealDebridSettings, builder: RestClient.Builder, private val validator: Validator) {
    private val factory = JdkClientHttpRequestFactory(HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build())
        .apply { setReadTimeout(Duration.ofSeconds(10)) }
    private val oauth = builder.clone().requestFactory(factory).baseUrl(settings.oauthUrl.toString()).build()
    private val rest = builder.clone().requestFactory(factory).baseUrl(settings.restUrl.toString()).build()
    private val clientId = settings.clientId

    fun start(): DeviceCode {
        val device = checked(oauth.get().uri { it.path("device/code")
            .queryParam("client_id", clientId).queryParam("new_credentials", "yes").build() }
            .retrieve().body<DeviceCode>())
        if (device.verificationUrl.scheme != "https" || device.verificationUrl.host !in setOf("real-debrid.com", "www.real-debrid.com")) {
            throw ResponseStatusException(HttpStatus.BAD_GATEWAY, "Invalid Real-Debrid verification URL")
        }
        return device
    }

    fun credentials(code: String): DeviceCredentials? = oauth.get().uri { it.path("device/credentials")
        .queryParam("client_id", clientId).queryParam("code", code).build() }
        .exchange { _, response ->
            // Real-Debrid returns 403 while device approval is pending.
            if (response.statusCode.value() == 403) null
            else if (response.statusCode.isError) throw ResponseStatusException(HttpStatus.BAD_GATEWAY, "Real-Debrid authorization failed; start again")
            else checked(response.bodyTo(DeviceCredentials::class.java))
        }

    fun tokens(credentials: DeviceCredentials, code: String): Tokens {
        val form = LinkedMultiValueMap<String, String>().apply {
            add("client_id", credentials.clientId)
            add("client_secret", credentials.clientSecret)
            add("code", code)
            add("grant_type", "http://oauth.net/grant_type/device/1.0")
        }
        return checked(oauth.post().uri("token").body(form).retrieve().body(Tokens::class.java)).also {
            if (!it.tokenType.equals("Bearer", ignoreCase = true)) {
                throw ResponseStatusException(HttpStatus.BAD_GATEWAY, "Unsupported Real-Debrid token type")
            }
        }
    }

    fun user(accessToken: String): RealDebridUser = checked(rest.get().uri("user")
        .headers { it.setBearerAuth(accessToken) }.retrieve().body<RealDebridUser>())

    private fun <T : Any> checked(value: T?): T {
        if (value == null || validator.validate(value).isNotEmpty()) {
            throw ResponseStatusException(HttpStatus.BAD_GATEWAY, "Invalid Real-Debrid response")
        }
        return value
    }
}
