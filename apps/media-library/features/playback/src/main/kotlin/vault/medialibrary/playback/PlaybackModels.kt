package vault.medialibrary.playback

import org.springframework.http.HttpStatus
import vault.medialibrary.ConnectionRef
import vault.medialibrary.DomainException
import java.net.URI
import java.time.Instant
import java.util.UUID

enum class PlaybackIntent { PLAY, COPY }

data class CreatePlaybackRequest(
    val entryId: UUID,
    val intent: PlaybackIntent = PlaybackIntent.PLAY,
)

data class Playback(
    val streamUrl: URI,
    val expiresAt: Instant,
)

data class PlayableEntry(
    val id: UUID,
    val mediaId: UUID,
    val connection: ConnectionRef,
    val name: String,
    val sourceId: String,
)

class PlaybackEntryNotFound : DomainException(HttpStatus.NOT_FOUND, "This entry is no longer available")

class PlaybackUnavailable(message: String) : DomainException(HttpStatus.CONFLICT, message)

class InvalidPlaybackTicket : DomainException(HttpStatus.GONE, "Playback link expired or invalid")
