package vault.medialibrary.crypto

import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.TinkJsonProtoKeysetFormat
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.aead.PredefinedAeadParameters
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import kotlin.test.assertFailsWith

internal class CryptoTests {
    private val context = EncryptionContext("test:account")
    private val keys by lazy {
        AeadConfig.register()
        KeysetHandle.generateNew(PredefinedAeadParameters.AES256_GCM, RegistryConfiguration.get())
    }
    private val json by lazy { keys.encryptedJson() }

    private fun KeysetHandle.encryptedJson(): EncryptedJson {
        val keyset = TinkJsonProtoKeysetFormat.serializeKeyset(
            this,
            RegistryConfiguration.get(),
            InsecureSecretKeyAccess.get(),
        )
        return EncryptedJson(loadAead(keyset), JsonMapper.builder().build())
    }

    private fun rotatedJson() = KeysetHandle
        .newBuilder(keys)
        .addEntry(
            KeysetHandle.generateEntryFromParameters(PredefinedAeadParameters.AES256_GCM).makePrimary().withRandomId(),
        ).build()
        .encryptedJson()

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
                    loadAead(key)
                }
            assertThat(error.message).isEqualTo(INVALID_KEYSET_MESSAGE)
            assertThat(error.message!!.contains(key)).isFalse()
        }
    }

    @Test
    fun `nested generic element types survive a round trip`() {
        val payload = listOf(mapOf("id" to 42L))
        val bytes = json.encrypt(payload, context)
        assertThat(json.decrypt<List<Map<String, Long>>>(bytes, context)).isEqualTo(payload)
    }

    @Test
    fun `blank encryption contexts are invalid`() {
        assertFailsWith<IllegalArgumentException> { EncryptionContext("  ") }
    }

    @Test
    fun `a different context is rejected`() {
        val bytes = json.encrypt("token", context)
        assertFailsWith<UnreadablePayloadException> { json.decrypt<String>(bytes, EncryptionContext("other")) }
    }

    @Test
    fun `invalid payloads never expose Jackson diagnostics`() {
        val bytes = json.encrypt("private-token", context)
        val failure = assertFailsWith<UnreadablePayloadException> { json.decrypt<Int>(bytes, context) }
        assertThat(failure.message).doesNotContain("private-token")
        assertThat(failure.cause).isNull()
    }

    @Test
    fun `rotated keysets can read earlier ciphertext`() {
        val bytes = json.encrypt("token", context)
        assertThat(rotatedJson().decrypt<String>(bytes, context)).isEqualTo("token")
    }

    @Test
    fun `old keys cannot read ciphertext created after rotation`() {
        val bytes = rotatedJson().encrypt("token", context)
        assertFailsWith<UnreadablePayloadException> { json.decrypt<String>(bytes, context) }
    }
}
