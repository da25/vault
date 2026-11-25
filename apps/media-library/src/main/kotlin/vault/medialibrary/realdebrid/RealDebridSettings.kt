package vault.medialibrary.realdebrid

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import jakarta.validation.constraints.NotBlank
import java.net.URI

@Validated
@ConfigurationProperties("app.real-debrid")
class RealDebridSettings(
    val clientId: String = "X245A4XAIBGVM",
    val allowedAccountIds: Set<Long> = emptySet(),
    @get:NotBlank val encryptionKey: String,
    val oauthUrl: URI = URI("https://api.real-debrid.com/oauth/v2/"),
    val restUrl: URI = URI("https://api.real-debrid.com/rest/1.0/")
)
