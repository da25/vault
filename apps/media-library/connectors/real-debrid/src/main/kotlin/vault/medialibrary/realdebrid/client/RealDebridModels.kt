package vault.medialibrary.realdebrid.client

import com.fasterxml.jackson.annotation.JsonProperty
import jakarta.validation.Validator
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Positive
import java.net.URI

// Secret-bearing wire objects deliberately do not generate toString().
class DeviceCode(
    @param:JsonProperty("device_code")
    @get:NotBlank
    val deviceCode: String,
    @param:JsonProperty("user_code")
    @get:NotBlank
    val userCode: String,
    @param:JsonProperty("verification_url")
    val verificationUrl: URI,
    @param:JsonProperty("expires_in")
    @get:Positive
    @get:Max(3600)
    val expiresIn: Long,
    @get:Positive
    @get:Max(60)
    val interval: Int,
)

class DeviceCredentials(
    @param:JsonProperty("client_id")
    @get:NotBlank
    val clientId: String,
    @param:JsonProperty("client_secret")
    @get:NotBlank
    val clientSecret: String,
)

class RealDebridTokens(
    @param:JsonProperty("access_token")
    @get:NotBlank
    val accessToken: String,
    @param:JsonProperty("refresh_token")
    @get:NotBlank
    val refreshToken: String,
    @param:JsonProperty("expires_in")
    @get:Positive
    val expiresIn: Long,
    @param:JsonProperty("token_type")
    val tokenType: String,
)

class RealDebridUser(
    @get:Positive
    val id: Long,
    @get:NotBlank
    val username: String,
    @get:NotBlank
    val email: String,
)

class UnrestrictedLink(
    @get:NotBlank
    val download: String,
    @get:NotBlank
    val filename: String,
)

internal fun <T : Any> Validator.checked(value: T?): T {
    if (value == null || validate(value).isNotEmpty()) {
        throw RealDebridException("Invalid Real-Debrid response")
    }
    return value
}
