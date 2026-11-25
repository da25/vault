package vault.medialibrary.credentials

import jakarta.validation.constraints.NotBlank
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

@Validated
@ConfigurationProperties("app.real-debrid")
class CredentialSettings(@get:NotBlank val encryptionKey: String)
