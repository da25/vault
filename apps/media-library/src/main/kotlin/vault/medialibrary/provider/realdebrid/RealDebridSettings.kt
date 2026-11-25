package vault.medialibrary.provider.realdebrid

import jakarta.validation.constraints.NotBlank
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import java.net.URI

@Validated
@ConfigurationProperties("app.real-debrid")
class RealDebridSettings(@get:NotBlank val clientId: String, val oauthUrl: URI)
