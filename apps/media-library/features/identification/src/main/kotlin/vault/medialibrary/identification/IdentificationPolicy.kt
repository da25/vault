package vault.medialibrary.identification

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonProperty
import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

@ConfigurationProperties("app.identification")
data class IdentificationPolicy
@JsonCreator
constructor(
    @param:JsonProperty("model")
    val model: String,
    @param:JsonProperty("promptVersion")
    val promptVersion: String,
    @param:JsonProperty("batchSize")
    val batchSize: Int,
    @param:JsonProperty("concurrency")
    val concurrency: Int,
    @param:JsonProperty("toolCallLimit")
    val toolCallLimit: Int,
    @param:JsonProperty("attemptTimeout")
    val attemptTimeout: Duration,
    @param:JsonProperty("totalTimeout")
    val totalTimeout: Duration,
    @param:JsonProperty("heartbeatTimeout")
    val heartbeatTimeout: Duration,
    @param:JsonProperty("maxAttempts")
    val maxAttempts: Int,
    @param:JsonProperty("identificationVersion")
    val identificationVersion: Int = 1,
    @param:JsonProperty("metadataVersion")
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
