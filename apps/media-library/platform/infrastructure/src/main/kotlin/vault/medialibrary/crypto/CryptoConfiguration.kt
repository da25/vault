package vault.medialibrary.crypto

import com.google.crypto.tink.Aead
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.TinkJsonProtoKeysetFormat
import com.google.crypto.tink.aead.AeadConfig
import jakarta.validation.constraints.NotBlank
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.validation.annotation.Validated
import tools.jackson.databind.json.JsonMapper
import java.security.GeneralSecurityException

@Validated
@ConfigurationProperties("app.crypto")
class CryptoProperties(
    @get:NotBlank
    val keysetJson: String,
)

@Configuration(proxyBeanMethods = false)
internal class CryptoConfiguration {
    @Bean
    fun encryptedJson(properties: CryptoProperties, json: JsonMapper): EncryptedJson =
        EncryptedJson(loadAead(properties.keysetJson), json)
}

internal const val INVALID_KEYSET_MESSAGE = "app.crypto.keyset-json must be a valid Tink AEAD JSON keyset"

internal fun loadAead(keysetJson: String): Aead {
    AeadConfig.register()
    val registry = RegistryConfiguration.get()
    return try {
        TinkJsonProtoKeysetFormat
            .parseKeyset(keysetJson.trim(), registry, InsecureSecretKeyAccess.get())
            .getPrimitive(registry, Aead::class.java)
    } catch (_: GeneralSecurityException) {
        throw IllegalArgumentException(INVALID_KEYSET_MESSAGE)
    }
}
