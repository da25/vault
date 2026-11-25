package vault.medialibrary.login

import org.hibernate.validator.constraints.time.DurationMin
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import java.time.Duration

@Validated
@ConfigurationProperties("app.real-debrid")
class DeviceLoginSettings(@get:DurationMin(seconds = 1) val loginLease: Duration)
