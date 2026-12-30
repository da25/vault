package vault.medialibrary.watchlist.query

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import vault.medialibrary.library.LibraryAvailability
import vault.medialibrary.watchlist.WatchlistMovie
import vault.medialibrary.watchlist.WatchlistPage
import vault.medialibrary.watchlist.WatchlistSort
import vault.medialibrary.watchlist.WatchlistState
import vault.medialibrary.watchlist.simkl.SimklMovieUrls
import vault.medialibrary.watchlist.sync.WatchStatusRepository
import java.net.URI
import java.util.UUID

@Service
class WatchlistReader(
    private val queries: WatchlistQueries,
    private val repository: WatchStatusRepository,
    private val libraryLookup: LibraryAvailability,
) {
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    fun list(userId: UUID, sort: WatchlistSort, search: String, cursor: String?, limit: Int): WatchlistPage {
        val account = repository.watchlistAccount(userId)
            ?: return WatchlistPage(WatchlistState.DISCONNECTED, null, null, emptyList(), null)
        if (account.reconnectRequired) {
            return WatchlistPage(WatchlistState.RECONNECT_REQUIRED, null, null, emptyList(), null)
        }
        val page = queries.plannedMovies(account.id, sort, search, cursor, limit)
        val owned = libraryLookup.availableMovieIds(userId, page.items.mapTo(mutableSetOf()) { it.mediaId })
        return WatchlistPage(
            state = if (account.initialized) {
                WatchlistState.READY
            } else {
                WatchlistState.PENDING
            },
            revision = account.revision,
            lastCheckedAt = account.lastCheckedAt?.toInstant(),
            items = page.items.map { row -> toWatchlistMovie(row, row.mediaId in owned) },
            nextCursor = page.nextCursor,
        )
    }

    private fun toWatchlistMovie(row: WatchlistRow, inLibrary: Boolean): WatchlistMovie = WatchlistMovie(
        id = row.mediaId,
        needsDetails = row.needsDetails,
        title = row.title,
        year = row.year,
        backdropUrl = row.backdropUrl?.let(::parseUriOrNull) ?: row.posterUrl?.let(::parseUriOrNull),
        logoUrl = row.logoUrl?.let(::parseUriOrNull),
        youtubeTrailerKey = row.youtubeTrailerKey,
        providerUrl = SimklMovieUrls.movie(row.simklId, row.simklSlug),
        imdbId = row.imdbId,
        runtimeMinutes = row.runtimeMinutes,
        genres = row.genres,
        inLibrary = inLibrary,
    )

    private fun parseUriOrNull(raw: String): URI? = runCatching { URI.create(raw) }.getOrNull()
}
