package vault.medialibrary.sync

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonProperty
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Size
import vault.medialibrary.identification.IdentificationOutcome
import java.time.Instant
import java.util.UUID

internal const val SYNC_MEMO_CONNECTION_ID = "connectionId"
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

/** Final outcomes for entries selected by a sync, not a replacement for Temporal execution status. */
data class SyncResult
@JsonCreator
constructor(
    @param:JsonProperty("identified")
    val identified: Long = 0,
    @param:JsonProperty("unresolved")
    val unresolved: Long = 0,
    @param:JsonProperty("failed")
    val failed: Long = 0,
    @param:JsonProperty("skipped")
    val skipped: Long = 0,
    @param:JsonProperty("removed")
    val removed: Long = 0,
) {
    fun record(outcome: IdentificationOutcome): SyncResult = when (outcome) {
        IdentificationOutcome.IDENTIFIED -> copy(identified = identified + 1)
        IdentificationOutcome.UNRESOLVED -> copy(unresolved = unresolved + 1)
        IdentificationOutcome.FAILED -> copy(failed = failed + 1)
        IdentificationOutcome.SKIPPED -> copy(skipped = skipped + 1)
    }

    operator fun plus(other: SyncResult): SyncResult = SyncResult(
        identified + other.identified,
        unresolved + other.unresolved,
        failed + other.failed,
        skipped + other.skipped,
        removed + other.removed,
    )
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
