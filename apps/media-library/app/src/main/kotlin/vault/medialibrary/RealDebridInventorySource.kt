package vault.medialibrary

import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Component
import vault.medialibrary.jooq.enums.ServiceProvider
private val logger = KotlinLogging.logger {}

@Component
internal class RealDebridInventorySource(
    private val access: RealDebridAccess,
    private val client: RealDebridClient,
) : ProviderInventorySource {
    override val provider: ServiceProvider = ServiceProvider.real_debrid

    override fun listPage(connection: LinkedAccount, page: Int, limit: Int): InventoryPage {
        require(page > 0)
        require(limit in 1..MAX_TORRENT_PAGE_SIZE)
        val result = access.authorized(connection) { token -> client.torrents(token, page, limit) }
        logger.atInfo {
            message = "Real-Debrid torrent page read"
            payload = mapOf("connectionId" to connection.id, "page" to page, "entryCount" to result.entries.size)
        }
        return InventoryPage(
            entries = result.entries.map { torrent ->
                InventoryItem(
                    sourceId = torrent.id,
                    name = torrent.filename,
                    infoHash = torrent.hash,
                    sizeBytes = torrent.bytes,
                    available = torrent.downloaded,
                    addedAt = torrent.added,
                    completedAt = torrent.ended,
                )
            },
            totalCount = result.totalCount,
        )
    }
}
