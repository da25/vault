package vault.medialibrary

import com.google.crypto.tink.Aead
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.TinkJsonProtoKeysetFormat
import com.google.crypto.tink.aead.AeadConfig
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.security.GeneralSecurityException

@Configuration(proxyBeanMethods = false)
class CryptoConfiguration {
    @Bean
    fun credentialAead(settings: CredentialSettings): Aead = parseKeysetAead(settings.encryptionKey)

    companion object {
        init {
            AeadConfig.register()
        }

        const val INVALID_KEYSET_MESSAGE = "app.credentials.encryption-key must be a valid Tink AEAD JSON keyset"

        fun parseKeysetAead(keysetJson: String): Aead = try {
            TinkJsonProtoKeysetFormat
                .parseKeyset(keysetJson.trim(), RegistryConfiguration.get(), InsecureSecretKeyAccess.get())
                .getPrimitive(RegistryConfiguration.get(), Aead::class.java)
        } catch (_: GeneralSecurityException) {
            throw IllegalArgumentException(INVALID_KEYSET_MESSAGE)
        }
    }
}
