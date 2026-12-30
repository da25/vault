package vault.medialibrary.realdebrid.authorization

import org.hibernate.validator.constraints.time.DurationMin
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import java.time.Duration

@Validated
@ConfigurationProperties("app.real-debrid")
class DeviceAuthorizationProperties(
    @get:DurationMin(seconds = 1)
    val authorizationLease: Duration,
) {
    init {
        require(authorizationLease >= Duration.ofSeconds(1)) {
            "app.real-debrid.authorization-lease must be at least 1s"
        }
    }
}
