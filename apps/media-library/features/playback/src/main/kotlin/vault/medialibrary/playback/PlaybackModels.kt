package vault.medialibrary.playback

import com.fasterxml.jackson.annotation.JsonSubTypes
import com.fasterxml.jackson.annotation.JsonTypeInfo
import jakarta.validation.constraints.Positive
import org.springframework.http.HttpStatus
import vault.medialibrary.DomainException
import java.util.UUID

data class PlayRequest(
    val entryId: UUID,
    @get:Positive
    val fileId: Int? = null,
)

data class EntrySize(
    val entryId: UUID,
    val bytes: Long?,
)

data class FileChoice(
    val id: Int,
    val path: String,
    val bytes: Long,
)

@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "status")
@JsonSubTypes(
    JsonSubTypes.Type(value = PlayResult.Ready::class, name = "ready"),
    JsonSubTypes.Type(value = PlayResult.ChooseFile::class, name = "choose_file"),
)
sealed interface PlayResult {
    data class Ready(
        val playlistUrl: String,
        val streamUrl: String,
    ) : PlayResult

    data class ChooseFile(val files: List<FileChoice>) : PlayResult
}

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
