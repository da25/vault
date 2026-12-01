package vault.medialibrary.identification

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonProperty
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import org.hibernate.validator.constraints.time.DurationMin
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import java.time.Duration

@Validated
@ConfigurationProperties("app.identification")
data class IdentificationPolicy
@JsonCreator
constructor(
    @param:JsonProperty("model")
    @get:NotBlank
    val model: String,
    @param:JsonProperty("promptVersion")
    @get:NotBlank
    val promptVersion: String,
    @param:JsonProperty("batchSize")
    @get:Min(1)
    @get:Max(100)
    val batchSize: Int,
    @param:JsonProperty("concurrency")
    @get:Min(1)
    @get:Max(16)
    val concurrency: Int,
    @param:JsonProperty("toolCallLimit")
    @get:Min(1)
    @get:Max(100)
    val toolCallLimit: Int,
    @param:JsonProperty("attemptTimeout")
    @get:DurationMin(seconds = 30)
    val attemptTimeout: Duration,
    @param:JsonProperty("totalTimeout")
    @get:DurationMin(seconds = 30)
    val totalTimeout: Duration,
    @param:JsonProperty("heartbeatTimeout")
    @get:DurationMin(seconds = 61)
    val heartbeatTimeout: Duration,
    @param:JsonProperty("maxAttempts")
    @get:Min(1)
    val maxAttempts: Int,
    @param:JsonProperty("identificationVersion")
    @get:Min(1)
    val identificationVersion: Int = 1,
    @param:JsonProperty("metadataVersion")
    @get:Min(1)
    val metadataVersion: Int = 1,
) {
    init {
        require(model.isNotBlank() && promptVersion.isNotBlank()) {
            "Identification model and prompt-version must be nonblank"
        }
        require(batchSize in 1..100) { "Identification batch-size must be in 1..100" }
        require(concurrency in 1..16) { "Identification concurrency must be in 1..16" }
        require(toolCallLimit in 1..100) { "Identification tool-call-limit must be in 1..100" }
        require(maxAttempts > 0) { "Identification max-attempts must be positive" }
        require(identificationVersion > 0) { "Identification version must be positive" }
        require(metadataVersion > 0) { "Metadata version must be positive" }
        require(attemptTimeout >= Duration.ofSeconds(30) && totalTimeout >= attemptTimeout) {
            "Identification attempt-timeout must be at least 30s and no longer than total-timeout"
        }
        require(heartbeatTimeout > Duration.ofSeconds(60) && heartbeatTimeout < attemptTimeout) {
            "Identification heartbeat-timeout must be above 60s and below attempt-timeout"
        }
    }
}
