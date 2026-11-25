package vault.medialibrary.connection

import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import vault.medialibrary.provider.realdebrid.MAX_TORRENT_PAGE_SIZE
import vault.medialibrary.provider.realdebrid.TorrentPage
import vault.medialibrary.security.AppPrincipal
import java.util.UUID

@RestController
class ConnectionController(
    private val connections: ConnectionRepository,
    private val provider: ConnectionTorrentsService,
) {
    @GetMapping("/api/connections")
    fun list(@AuthenticationPrincipal principal: AppPrincipal): List<ConnectionSummary> =
        connections.findByUserId(principal.userId)

    @GetMapping("/api/connections/{id}/torrents")
    fun torrents(
        @AuthenticationPrincipal principal: AppPrincipal,
        @PathVariable id: UUID,
        @RequestParam(defaultValue = "1") @Min(1) page: Int,
        @RequestParam(defaultValue = "100") @Min(1) @Max(MAX_TORRENT_PAGE_SIZE.toLong()) limit: Int,
    ): TorrentPage = provider.torrents(userId = principal.userId, connectionId = id, page = page, limit = limit)
}
