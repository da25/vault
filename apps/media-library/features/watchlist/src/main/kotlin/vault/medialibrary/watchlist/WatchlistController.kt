package vault.medialibrary.watchlist

import jakarta.validation.Valid
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Size
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import vault.medialibrary.connection.ProviderNotConfiguredException
import vault.medialibrary.connection.provider.ProviderCapability
import vault.medialibrary.connection.provider.ServiceCatalog
import vault.medialibrary.identity.AppPrincipal
import vault.medialibrary.watchlist.enrichment.SimklMovieEnrichment
import vault.medialibrary.watchlist.query.WatchlistReader
import vault.medialibrary.watchlist.sync.SimklRefreshCoordinator
import java.util.UUID
import java.util.concurrent.CompletableFuture
import org.springframework.http.MediaType as HttpMediaType

data class WatchlistDetailsRequest(
    @field:Size(min = 1, max = 36)
    val ids: Set<@NotNull UUID>,
)

private const val WATCHLIST_PATH = "/api/watchlist"
private const val MAX_SEARCH_LENGTH = 150
private const val MAX_CURSOR_LENGTH = 4096
private const val DEFAULT_WATCHLIST_LIMIT = "18"
private const val MAX_WATCHLIST_LIMIT = 36L

@RestController
@RequestMapping(WATCHLIST_PATH, produces = [HttpMediaType.APPLICATION_JSON_VALUE])
internal class WatchlistController(
    private val services: ServiceCatalog,
    private val watchlist: WatchlistReader,
    private val coordinator: SimklRefreshCoordinator,
    private val enrichment: SimklMovieEnrichment,
) {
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

    @PostMapping("/refresh")
    fun refreshWatchlist(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @RequestParam(defaultValue = "false")
        force: Boolean,
    ): CompletableFuture<WatchlistRefresh> {
        requireConfigured()
        return coordinator.refreshAsync(principal.userId, force)
    }

    @PostMapping("/details")
    fun enrichWatchlist(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @Valid
        @RequestBody
        request: WatchlistDetailsRequest,
    ): CompletableFuture<Int> {
        requireConfigured()
        return enrichment.enrich(principal.userId, request.ids)
    }

    private fun requireConfigured() {
        if (!services.offers(ProviderCapability.WATCHLIST)) {
            throw ProviderNotConfiguredException()
        }
    }
}
