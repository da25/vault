package vault.medialibrary.credentials

import com.google.crypto.tink.Aead
import org.springframework.stereotype.Component
import tools.jackson.databind.json.JsonMapper
import java.security.GeneralSecurityException

/** AEAD JSON codec backed by a Spring-managed Tink [Aead] primitive (supports multi-key rotation). */
@Component
class CredentialCodec(
    private val aead: Aead,
    private val json: JsonMapper,
) {
    fun encode(state: Any, associatedData: ByteArray = EMPTY_ASSOCIATED_DATA): ByteArray =
        aead.encrypt(json.writeValueAsBytes(state), associatedData)

    fun <T> decode(bytes: ByteArray, type: Class<T>, associatedData: ByteArray = EMPTY_ASSOCIATED_DATA): T {
        val plaintext =
            try {
                aead.decrypt(bytes, associatedData)
            } catch (_: GeneralSecurityException) {
                throw IllegalStateException("Encrypted payload could not be decrypted")
            }
        return json.readValue(plaintext, type)
    }

    private companion object {
        val EMPTY_ASSOCIATED_DATA = ByteArray(0)
    }
}
