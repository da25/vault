package vault.medialibrary.connection

import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Service
import vault.medialibrary.provider.realdebrid.MAX_TORRENT_PAGE_SIZE
import vault.medialibrary.provider.realdebrid.RealDebridClient
import vault.medialibrary.provider.realdebrid.TorrentPage
import java.util.UUID

private val logger = KotlinLogging.logger {}

@Service
class ConnectionTorrentsService(
    private val access: RealDebridAccess,
    private val provider: RealDebridClient,
) {
    fun torrents(
        userId: UUID,
        connectionId: UUID,
        page: Int,
        limit: Int,
        authorizationGeneration: UUID? = null,
    ): TorrentPage {
        require(page > 0)
        require(limit in 1..MAX_TORRENT_PAGE_SIZE)
        val result =
            access.authorized(
                userId,
                connectionId,
                authorizationGeneration,
            ) { token -> provider.torrents(token, page, limit) }
        logger.atInfo {
            message = "Real-Debrid torrent page read"
            payload = mapOf("connectionId" to connectionId, "page" to page, "entryCount" to result.entries.size)
        }
        return result
    }
}
