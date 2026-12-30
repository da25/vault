package vault.medialibrary.sync.temporal

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

@ConfigurationProperties("app.sync")
class SyncProperties(
    val taskQueue: String,
    val identificationTaskQueue: String = "identification",
    val connectorMaxConcurrentActivities: Int = 8,
    val connectorActivitiesPerSecond: Double = 5.0,
    val identificationMaxConcurrentActivities: Int = 16,
    val identificationActivitiesPerSecond: Double = 20.0,
    val cleanupInterval: Duration = Duration.ofDays(30),
    val staleEntryCleanupInterval: Duration = Duration.ofDays(1),
    val cleanupJitter: Duration = Duration.ofSeconds(15),
    val deploymentName: String = "",
    val buildId: String = "",
    val resultTimeout: Duration = Duration.ofSeconds(5),
) {
    init {
        require(deploymentName.isBlank() == buildId.isBlank()) {
            "Set both app.sync.deployment-name and app.sync.build-id for worker versioning, or leave both blank"
        }

        require(taskQueue.isNotBlank()) { "app.sync.task-queue must be nonblank" }
        require(identificationTaskQueue.isNotBlank()) { "app.sync.identification-task-queue must be nonblank" }
        require(connectorMaxConcurrentActivities in 1..64) {
            "app.sync.connector-max-concurrent-activities must be in 1..64"
        }
        require(connectorActivitiesPerSecond >= 0.1) {
            "app.sync.connector-activities-per-second must be at least 0.1"
        }
        require(identificationMaxConcurrentActivities in 1..64) {
            "app.sync.identification-max-concurrent-activities must be in 1..64"
        }
        require(identificationActivitiesPerSecond >= 0.1) {
            "app.sync.identification-activities-per-second must be at least 0.1"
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
