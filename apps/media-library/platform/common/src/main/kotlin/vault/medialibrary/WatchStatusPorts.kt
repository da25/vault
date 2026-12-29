package vault.medialibrary

import java.time.OffsetDateTime
import java.util.UUID

enum class WatchStatusMutation {
    PLAN_TO_WATCH,
    WATCHED,
    REMOVED,
}

data class WatchStatusUpdateResult(
    val status: WatchStatusMutation,
    val watchedAt: OffsetDateTime? = null,
)

/** Capability port for mutating a user's watch status (e.g. Simkl two-way sync). */
interface WatchStatusWriter {
    fun updateMovieStatus(userId: UUID, mediaId: UUID, status: WatchStatusMutation): WatchStatusUpdateResult
}

/** Best-effort, non-blocking playback check-in port (e.g. Simkl `POST /scrobble/checkin`). */
interface PlaybackCheckin {
    fun recordMovieCheckin(userId: UUID, mediaId: UUID)
}
