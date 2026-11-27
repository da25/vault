package vault.medialibrary.identification

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonProperty

/** Final outcomes for entries selected by a sync, not a replacement for Temporal execution status. */
data class IdentificationSummary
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
    fun record(outcome: IdentificationOutcome): IdentificationSummary = when (outcome) {
        IdentificationOutcome.IDENTIFIED -> copy(identified = identified + 1)
        IdentificationOutcome.UNRESOLVED -> copy(unresolved = unresolved + 1)
        IdentificationOutcome.FAILED -> copy(failed = failed + 1)
        IdentificationOutcome.SKIPPED -> copy(skipped = skipped + 1)
    }

    operator fun plus(other: IdentificationSummary): IdentificationSummary = IdentificationSummary(
        identified + other.identified,
        unresolved + other.unresolved,
        failed + other.failed,
        skipped + other.skipped,
        removed + other.removed,
    )
}
