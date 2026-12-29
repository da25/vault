package vault.medialibrary

import java.util.UUID

enum class WatchStatus {
    NONE,
    PLAN_TO_WATCH,
    WATCHED,
    DROPPED,
}

/** Capability port for mutating a user's watch status (e.g. Simkl two-way sync). */
interface WatchStatusWriter {
    fun updateMovieStatus(userId: UUID, mediaId: UUID, status: WatchStatus)
}

/** Best-effort, non-blocking playback check-in port (e.g. Simkl `POST /scrobble/checkin`). */
interface PlaybackCheckin {
    fun recordMovieCheckin(userId: UUID, mediaId: UUID)
}
