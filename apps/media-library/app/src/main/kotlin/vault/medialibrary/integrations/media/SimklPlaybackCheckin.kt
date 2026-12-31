package vault.medialibrary.integrations.media

import org.springframework.stereotype.Component
import vault.medialibrary.playback.PlaybackCheckin
import vault.medialibrary.watchlist.simkl.WatchStatusWriter
import java.util.UUID

@Component
class SimklPlaybackCheckin(private val writer: WatchStatusWriter) : PlaybackCheckin {
    override fun record(userId: UUID, movieId: UUID) {
        Thread.startVirtualThread {
            try {
                writer.checkin(userId, movieId)
            } catch (_: RuntimeException) {
                // A best-effort check-in cannot revoke an issued playback ticket.
            }
        }
    }
}
