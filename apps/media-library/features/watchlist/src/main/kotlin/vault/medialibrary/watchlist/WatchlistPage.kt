package vault.medialibrary.watchlist

import java.net.URI
import java.time.Instant
import java.util.UUID

enum class WatchlistSort { RECENT, RELEASED, TITLE }

data class WatchlistMovie(
    val id: UUID,
    val needsDetails: Boolean,
    val title: String,
    val year: Int?,
    val backdropUrl: URI?,
    val logoUrl: URI?,
    val youtubeTrailerKey: String?,
    val runtimeMinutes: Int?,
    val genres: List<String>,
)

enum class WatchlistState { DISCONNECTED, RECONNECT_REQUIRED, PENDING, READY }

data class WatchlistPage(
    val state: WatchlistState,
    val revision: UUID?,
    val lastCheckedAt: Instant?,
    val items: List<WatchlistMovie>,
    val nextCursor: String?,
)

data class WatchlistRefresh(
    val revision: UUID?,
    val lastCheckedAt: Instant?,
)
