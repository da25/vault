package vault.medialibrary.crypto

import com.google.crypto.tink.Aead
import tools.jackson.core.JacksonException
import tools.jackson.databind.json.JsonMapper
import java.security.GeneralSecurityException
import kotlin.reflect.KType
import kotlin.reflect.javaType
import kotlin.reflect.typeOf

/** Stable, non-secret purpose and identifiers authenticated alongside the ciphertext. */
@JvmInline
value class EncryptionContext(val value: String) {
    init {
        require(value.isNotBlank())
    }
}

class EncryptedJson internal constructor(
    private val aead: Aead,
    private val json: JsonMapper,
) {
    fun encrypt(value: Any, context: EncryptionContext): ByteArray =
        aead.encrypt(json.writeValueAsBytes(value), context.value.encodeToByteArray())

    inline fun <reified T : Any> decrypt(ciphertext: ByteArray, context: EncryptionContext): T =
        decrypt(ciphertext, context, typeOf<T>())

    @PublishedApi
    @OptIn(ExperimentalStdlibApi::class)
    internal fun <T : Any> decrypt(ciphertext: ByteArray, context: EncryptionContext, type: KType): T {
        val plaintext = try {
            aead.decrypt(ciphertext, context.value.encodeToByteArray())
        } catch (_: GeneralSecurityException) {
            throw UnreadablePayloadException()
        }

        // Jackson diagnostics may contain tokens or private URLs. Never attach them to the public failure.
        return try {
            json.readValue<T>(plaintext, json.typeFactory.constructType(type.javaType))
                ?: throw UnreadablePayloadException()
        } catch (_: JacksonException) {
            throw UnreadablePayloadException()
        }
    }
}

class UnreadablePayloadException : RuntimeException("Encrypted payload could not be read")
