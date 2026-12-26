package vault.medialibrary.watchlist

import java.net.URI
import java.util.UUID

enum class WatchlistSort { RECENT, RELEASED, TITLE }

data class WatchlistMedia(
    val id: String,
    val simklId: Long,
    val title: String,
    val year: Int?,
    val backdropUrl: URI?,
    val logoUrl: URI?,
    val youtubeTrailerKey: String?,
    val simklUrl: URI,
    val imdbId: String?,
    val tmdbId: Long?,
    val rating: Double?,
    val runtimeMinutes: Int?,
    val genres: List<String>,
    val libraryMediaId: UUID? = null,
)

data class WatchlistPage(
    val connected: Boolean,
    val accountName: String?,
    val items: List<WatchlistMedia>,
    val nextCursor: String?,
)

interface WatchlistProvider {
    fun list(userId: UUID, sort: WatchlistSort, search: String, cursor: String?, limit: Int): WatchlistPage
}
