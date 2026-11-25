package vault.medialibrary.connection

import org.hibernate.validator.constraints.time.DurationMin
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import java.time.Duration

@Validated
@ConfigurationProperties("app.real-debrid")
class ConnectionSettings(@get:DurationMin(seconds = 1) val refreshLease: Duration)
