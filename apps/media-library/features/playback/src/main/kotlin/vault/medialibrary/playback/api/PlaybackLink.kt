package vault.medialibrary.playback.api

import vault.medialibrary.playback.PlaybackIntent
import java.net.URI
import java.time.Instant
import java.util.UUID

data class CreatePlaybackRequest(
    val copyId: UUID,
    val intent: PlaybackIntent = PlaybackIntent.PLAY,
)

// The path contains a bearer credential. Do not generate a toString containing it.
internal class PlaybackLink(
    val streamUrl: URI,
    val expiresAt: Instant,
)
