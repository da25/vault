package vault.medialibrary

import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.TinkJsonProtoKeysetFormat
import com.google.crypto.tink.aead.PredefinedAeadParameters
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import kotlin.test.assertFailsWith

internal class CryptoTests {
    private val json = JsonMapper.builder().build()

    @Test
    fun `invalid encryption keys explain the required configuration without exposing the value`() {
        for (key in listOf(
            $$"""${CONNECTION_ENCRYPTION_KEY}""",
            "AA==",
            "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=",
            "{}",
        )) {
            val error =
                assertFailsWith<IllegalArgumentException> {
                    CryptoConfiguration.parseKeysetAead(key)
                }
            assertThat(error.message).isEqualTo(CryptoConfiguration.INVALID_KEYSET_MESSAGE)
            assertThat(error.message!!.contains(key)).isFalse()
        }
    }

    @Test
    fun `Tink keyset rotation decrypts prior ciphertexts and enforces associated data binding`() {
        val initialHandle =
            KeysetHandle.generateNew(PredefinedAeadParameters.AES256_GCM, RegistryConfiguration.get())
        val initialJson =
            TinkJsonProtoKeysetFormat.serializeKeyset(
                initialHandle,
                RegistryConfiguration.get(),
                InsecureSecretKeyAccess.get(),
            )
        val initialCodec = CredentialCodec(CryptoConfiguration.parseKeysetAead(initialJson), json)

        val payload = mapOf("token" to "synthetic-secret")
        val oldCiphertext = initialCodec.encode(payload, "PLAYLIST".toByteArray())

        val rotatedHandle =
            KeysetHandle
                .newBuilder(initialHandle)
                .addEntry(
                    KeysetHandle
                        .generateEntryFromParameters(PredefinedAeadParameters.AES256_GCM)
                        .withRandomId()
                        .makePrimary(),
                ).build()
        val rotatedJson =
            TinkJsonProtoKeysetFormat.serializeKeyset(
                rotatedHandle,
                RegistryConfiguration.get(),
                InsecureSecretKeyAccess.get(),
            )
        val rotatedCodec = CredentialCodec(CryptoConfiguration.parseKeysetAead(rotatedJson), json)

        assertThat(rotatedCodec.decode(oldCiphertext, Map::class.java, "PLAYLIST".toByteArray())).isEqualTo(payload)
        assertFailsWith<IllegalStateException> {
            rotatedCodec.decode(oldCiphertext, Map::class.java, "STREAM".toByteArray())
        }

        val newCiphertext = rotatedCodec.encode(payload)
        assertThat(rotatedCodec.decode(newCiphertext, Map::class.java)).isEqualTo(payload)
        assertFailsWith<IllegalStateException> { initialCodec.decode(newCiphertext, Map::class.java) }
    }
}
