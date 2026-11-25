package vault.medialibrary.realdebrid

import org.springframework.security.crypto.encrypt.AesGcmBytesEncryptor
import org.springframework.stereotype.Component
import tools.jackson.databind.json.JsonMapper
import java.util.Base64
import javax.crypto.spec.SecretKeySpec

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
