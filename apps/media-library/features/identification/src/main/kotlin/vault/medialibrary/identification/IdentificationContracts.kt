package vault.medialibrary.identification

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonProperty
import vault.medialibrary.inventory.ScanScope
import java.time.Instant
import java.util.UUID

const val IDENTIFICATION_PROMPT_VERSION = "entry-identification-v4"

data class IdentificationCommand
@JsonCreator
constructor(
    @param:JsonProperty("scope")
    val scope: ScanScope,
    @param:JsonProperty("entryId")
    val entryId: UUID,
    @param:JsonProperty("policy")
    val policy: IdentificationPolicy,
)

data class EntrySnapshot(
    val command: IdentificationCommand,
    val sourceId: String,
    val name: String,
    val hash: String,
    val sizeBytes: Long,
    val leaseId: UUID,
    val deadline: Instant,
)

sealed interface Identification {
    data class Identified(
        val tmdbId: Long,
        val evidenceSummary: String,
        val resolution: String?,
    ) : Identification {
        init {
            require(tmdbId > 0) { "Identified tmdbId must be positive" }
            require(evidenceSummary.isNotBlank()) { "Identified evidenceSummary must be nonblank" }
        }
    }

    data class Unresolved(val reason: String) : Identification {
        init {
            require(reason.isNotBlank()) { "Unresolved reason must be nonblank" }
        }
    }
}

enum class IdentificationOutcome { IDENTIFIED, UNRESOLVED, FAILED, SKIPPED }

class IdentificationRejected(message: String) : RuntimeException(message)

class IdentificationWriteRejected : RuntimeException("Identification no longer has write permission")
