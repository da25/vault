package vault.medialibrary.realdebrid

import com.fasterxml.jackson.annotation.JsonSubTypes
import com.fasterxml.jackson.annotation.JsonTypeInfo
import org.springframework.security.crypto.encrypt.AesGcmBytesEncryptor
import org.springframework.stereotype.Component
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.util.Base64
import javax.crypto.spec.SecretKeySpec

// Stable persisted stage names are independent of Kotlin class/package names.
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "stage")
@JsonSubTypes(
    JsonSubTypes.Type(value = AwaitingApproval::class, name = "awaiting_approval"),
    JsonSubTypes.Type(value = Approved::class, name = "approved"),
    JsonSubTypes.Type(value = Authorized::class, name = "authorized")
)
sealed interface LoginState {
    val device: DeviceCode
}

class AwaitingApproval(override val device: DeviceCode) : LoginState
class Approved(override val device: DeviceCode, val credentials: DeviceCredentials) : LoginState
class Authorized(
    override val device: DeviceCode,
    val credentials: DeviceCredentials,
    val tokens: Tokens,
    val tokensExpireAt: Instant
) : LoginState

@Component
class LoginStateCodec(settings: RealDebridSettings, private val json: JsonMapper) {
    private val encryptor = encryptionKey(settings.encryptionKey).let { key ->
        require(key.size == 32) { "app.real-debrid.encryption-key must be a base64-encoded 32-byte key" }
        AesGcmBytesEncryptor.withSecretKey(SecretKeySpec(key, "AES")).build()
    }

    fun encode(state: Any): ByteArray = encryptor.encrypt(json.writeValueAsBytes(state))
    fun <T> decode(bytes: ByteArray, type: Class<T>): T = json.readValue(encryptor.decrypt(bytes), type)

    fun loginState(bytes: ByteArray): LoginState {
        val tree = json.readTree(encryptor.decrypt(bytes))
        // Old attempts last at most an hour. Saved connection credentials keep their original format.
        if (!tree.has("stage")) throw LoginExpired("Login format changed; cancel this attempt and start again")
        return json.treeToValue(tree, LoginState::class.java)
    }

    private fun encryptionKey(value: String): ByteArray = try {
        Base64.getDecoder().decode(value)
    } catch (_: IllegalArgumentException) {
        throw IllegalArgumentException("app.real-debrid.encryption-key must be a base64-encoded 32-byte key")
    }
}
