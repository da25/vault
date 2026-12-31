package vault.medialibrary

import org.springframework.stereotype.Component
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
