package vault.medialibrary.sync

import vault.medialibrary.identification.IdentificationSummary
import java.util.UUID

data class SyncStarted(val runId: UUID)

/** Public sync lifecycle; independent of Temporal's wire enum. */
enum class SyncState { RUNNING, PAUSED, COMPLETED, FAILED, CANCELED, TERMINATED, TIMED_OUT }

// Execution state describes orchestration, not whether every entry was identified.
data class SyncStatus(
    val runId: UUID,
    val status: SyncState,
    val result: IdentificationSummary?,
)
