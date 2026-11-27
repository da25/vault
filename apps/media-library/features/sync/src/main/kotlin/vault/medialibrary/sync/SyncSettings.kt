package vault.medialibrary.sync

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
    @get:Min(1)
    @get:Max(16)
    val connectionConcurrency: Int,
    @get:DurationMin(seconds = 30)
    val cleanupInterval: Duration = Duration.ofDays(30),
    @get:DurationMin(seconds = 0)
    val cleanupJitter: Duration = Duration.ofSeconds(15),
    @get:DurationMin(seconds = 1)
    val resultTimeout: Duration = Duration.ofSeconds(5),
    @get:DurationMin(seconds = 0)
    val autoSyncCooldown: Duration = Duration.ofMinutes(5),
) {
    init {
        require(taskQueue.isNotBlank()) { "app.sync.task-queue must be nonblank" }
        require(connectionConcurrency in 1..16) { "app.sync.connection-concurrency must be in 1..16" }
        require(cleanupInterval >= Duration.ofSeconds(30)) { "app.sync.cleanup-interval must be at least 30s" }
        require(!cleanupJitter.isNegative && cleanupJitter < cleanupInterval) {
            "app.sync.cleanup-jitter must be non-negative and less than cleanup-interval"
        }
        require(resultTimeout >= Duration.ofSeconds(1)) { "app.sync.result-timeout must be at least 1s" }
        require(!autoSyncCooldown.isNegative) { "app.sync.auto-sync-cooldown must be non-negative" }
    }
}
