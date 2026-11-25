package vault.medialibrary.realdebrid

import org.springframework.security.crypto.encrypt.AesGcmBytesEncryptor
import org.springframework.stereotype.Component
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.util.Base64
import javax.crypto.spec.SecretKeySpec

class LoginState(
    val device: DeviceCode,
    val credentials: DeviceCredentials? = null,
    val tokens: Tokens? = null,
    val tokensExpireAt: Instant? = null
)

@Component
class LoginStateCodec(settings: RealDebridSettings, private val json: JsonMapper) {
    private val encryptor = encryptionKey(settings.encryptionKey).let { key ->
        require(key.size == 32) { "app.real-debrid.encryption-key must be a base64-encoded 32-byte key" }
        AesGcmBytesEncryptor.withSecretKey(SecretKeySpec(key, "AES")).build()
    }

    fun encode(state: Any): ByteArray = encryptor.encrypt(json.writeValueAsBytes(state))
    fun <T> decode(bytes: ByteArray, type: Class<T>): T = json.readValue(encryptor.decrypt(bytes), type)

    private fun encryptionKey(value: String): ByteArray = try {
        Base64.getDecoder().decode(value)
    } catch (_: IllegalArgumentException) {
        throw IllegalArgumentException("app.real-debrid.encryption-key must be a base64-encoded 32-byte key")
    }
}
