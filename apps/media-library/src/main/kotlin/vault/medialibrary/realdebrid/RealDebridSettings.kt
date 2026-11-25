package vault.medialibrary.realdebrid

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import jakarta.validation.constraints.NotBlank
import org.hibernate.validator.constraints.time.DurationMin
import java.net.URI
import java.time.Duration

@Validated
@ConfigurationProperties("app.real-debrid")
class RealDebridSettings(
    @get:NotBlank val clientId: String,
    val allowedAccountIds: Set<Long> = emptySet(),
    @get:NotBlank val encryptionKey: String,
    val oauthUrl: URI,
    val restUrl: URI,
    @get:DurationMin(seconds = 1) val loginLease: Duration
)
