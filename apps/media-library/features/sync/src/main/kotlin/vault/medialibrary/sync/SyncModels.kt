package vault.medialibrary.sync

import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Size
import java.time.Instant
import java.util.UUID

internal const val SYNC_MEMO_RESULT = "result"

data class CreateSyncRequest(
    @get:Size(min = 1, max = 100)
    val connectionIds: Set<@NotNull UUID>,
)

/** Public sync lifecycle; independent of Temporal's wire enum. */
enum class SyncState(internal val visibilityValue: String) {
    RUNNING("Running"),
    PAUSED("Paused"),
    COMPLETED("Completed"),
    FAILED("Failed"),
    CANCELED("Canceled"),
    TERMINATED("Terminated"),
    TIMED_OUT("TimedOut"),
}

// Execution state describes orchestration, not whether every entry was identified.
data class Sync(
    val id: UUID,
    val connectionId: UUID,
    val status: SyncState,
    val startedAt: Instant,
    val finishedAt: Instant?,
    val result: SyncResult?,
)
