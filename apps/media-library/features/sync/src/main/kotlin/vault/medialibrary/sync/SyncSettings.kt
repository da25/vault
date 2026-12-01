package vault.medialibrary.sync

import jakarta.validation.constraints.DecimalMin
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import org.hibernate.validator.constraints.time.DurationMin
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import java.time.Duration

@Validated
@ConfigurationProperties("app.sync")
class SyncSettings(
    @get:NotBlank
    val taskQueue: String,
    @get:NotBlank
    val identificationTaskQueue: String = "identification",
    @get:Min(1)
    @get:Max(64)
    val connectorMaxConcurrentActivities: Int = 8,
    @get:DecimalMin("0.1")
    val connectorActivitiesPerSecond: Double = 5.0,
    @get:Min(1)
    @get:Max(64)
    val identificationMaxConcurrentActivities: Int = 16,
    @get:DecimalMin("0.1")
    val identificationActivitiesPerSecond: Double = 20.0,
    @get:DurationMin(seconds = 30)
    val cleanupInterval: Duration = Duration.ofDays(30),
    @get:DurationMin(seconds = 30)
    val staleEntryCleanupInterval: Duration = Duration.ofDays(1),
    @get:DurationMin(seconds = 0)
    val cleanupJitter: Duration = Duration.ofSeconds(15),
    @get:DurationMin(seconds = 1)
    val resultTimeout: Duration = Duration.ofSeconds(5),
) {
    init {
        require(taskQueue.isNotBlank()) { "app.sync.task-queue must be nonblank" }
        require(identificationTaskQueue.isNotBlank()) { "app.sync.identification-task-queue must be nonblank" }
        require(connectorMaxConcurrentActivities in 1..64) {
            "app.sync.connector-max-concurrent-activities must be in 1..64"
        }
        require(connectorActivitiesPerSecond > 0.0) {
            "app.sync.connector-activities-per-second must be positive"
        }
        require(identificationMaxConcurrentActivities in 1..64) {
            "app.sync.identification-max-concurrent-activities must be in 1..64"
        }
        require(identificationActivitiesPerSecond > 0.0) {
            "app.sync.identification-activities-per-second must be positive"
        }
        require(cleanupInterval >= Duration.ofSeconds(30)) { "app.sync.cleanup-interval must be at least 30s" }
        require(staleEntryCleanupInterval >= Duration.ofSeconds(30)) {
            "app.sync.stale-entry-cleanup-interval must be at least 30s"
        }
        require(!cleanupJitter.isNegative && cleanupJitter < cleanupInterval) {
            "app.sync.cleanup-jitter must be non-negative and less than cleanup-interval"
        }
        require(resultTimeout >= Duration.ofSeconds(1)) { "app.sync.result-timeout must be at least 1s" }
    }
}
