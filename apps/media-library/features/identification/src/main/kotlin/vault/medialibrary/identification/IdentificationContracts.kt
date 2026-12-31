package vault.medialibrary.identification

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonProperty
import vault.medialibrary.inventory.ScanScope
import java.time.Instant
import java.util.UUID

const val IDENTIFICATION_PROMPT_VERSION = "entry-identification-v5"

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

enum class IdentificationOutcome { IDENTIFIED, UNRESOLVED, FAILED, SKIPPED }

class IdentificationRejectedException(message: String) : RuntimeException(message)

class IdentificationWriteRejectedException : RuntimeException("Identification no longer has write permission")
