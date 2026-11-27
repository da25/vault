package vault.medialibrary.playback

import jakarta.validation.constraints.Positive
import org.springframework.http.HttpStatus
import vault.medialibrary.DomainException
import java.util.UUID

data class PlayRequest(
    val entryId: UUID,
    @get:Positive
    val fileId: Int? = null,
)

data class PlayResult(val streamUrl: String)

data class PlayableEntry(
    val id: UUID,
    val userId: UUID,
    val connectionId: UUID,
    val authorizationGeneration: UUID,
    val name: String,
    val sourceId: String,
)

class PlaybackEntryNotFound : DomainException(HttpStatus.NOT_FOUND, "This entry is no longer available")

class PlaybackUnavailable(message: String) : DomainException(HttpStatus.CONFLICT, message)

class InvalidPlaybackTicket : DomainException(HttpStatus.GONE, "Playback link expired or invalid")
