package vault.medialibrary.watchlist

import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.Size
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import vault.medialibrary.identity.AppPrincipal
import org.springframework.http.MediaType as HttpMediaType

private const val WATCHLIST_PATH = "/api/watchlist"
private const val MAX_SEARCH_LENGTH = 150
private const val MAX_CURSOR_LENGTH = 64
private const val DEFAULT_WATCHLIST_LIMIT = "18"
private const val MAX_WATCHLIST_LIMIT = 36L

@RestController
@RequestMapping(WATCHLIST_PATH, produces = [HttpMediaType.APPLICATION_JSON_VALUE])
internal class WatchlistController(private val watchlist: SimklWatchlistService) {
    @GetMapping
    fun listWatchlist(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @RequestParam(defaultValue = "RELEASED")
        sort: WatchlistSort,
        @RequestParam(defaultValue = "")
        @Size(max = MAX_SEARCH_LENGTH)
        search: String,
        @RequestParam(required = false)
        @Size(max = MAX_CURSOR_LENGTH)
        cursor: String?,
        @RequestParam(defaultValue = DEFAULT_WATCHLIST_LIMIT)
        @Min(1)
        @Max(MAX_WATCHLIST_LIMIT)
        limit: Int,
    ): WatchlistPage = watchlist.list(principal.userId, sort, search, cursor, limit)
}
