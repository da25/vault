package vault.medialibrary.realdebrid

import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Component
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import vault.medialibrary.DebridInventoryPage
import vault.medialibrary.PlayableSource
import vault.medialibrary.ResolvedStream
import vault.medialibrary.connection.ProviderInventorySource
import vault.medialibrary.connection.ProviderPlaybackSource
import vault.medialibrary.connection.ProviderSourceDetailsReader
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.jooq.tables.records.ServiceConnectionRecord

private val logger = KotlinLogging.logger {}

@Component
internal class RealDebridInventorySource(
    private val access: RealDebridAccess,
    private val client: RealDebridClient,
) : ProviderInventorySource {
    override val provider: ServiceProvider = ServiceProvider.real_debrid

    override fun listPage(connection: ServiceConnectionRecord, page: Int, limit: Int): DebridInventoryPage {
        require(page > 0)
        require(limit in 1..MAX_TORRENT_PAGE_SIZE)
        val result = access.authorized(connection) { token -> client.torrents(token, page, limit) }
        logger.atInfo {
            message = "Real-Debrid torrent page read"
            payload = mapOf("connectionId" to connection.id, "page" to page, "entryCount" to result.entries.size)
        }
        return result
    }
}

@Component
internal class RealDebridSourceDetailsReader(
    private val access: RealDebridAccess,
    private val client: RealDebridClient,
    private val mapper: JsonMapper,
) : ProviderSourceDetailsReader {
    override val provider: ServiceProvider = ServiceProvider.real_debrid

    override fun readDetails(connection: ServiceConnectionRecord, sourceId: String): JsonNode {
        val detail = access.authorized(connection) { token -> client.torrentInfo(token, sourceId) }
        // Source links and credentials never enter model context.
        return mapper.valueToTree(
            mapOf(
                "filename" to detail.path("filename"),
                "original_filename" to detail.path("original_filename"),
                "files" to
                    detail.path("files").map { file ->
                        mapOf("path" to file.path("path"), "bytes" to file.path("bytes"))
                    },
            ),
        )
    }
}

@Component
internal class RealDebridPlaybackSource(
    private val access: RealDebridAccess,
    private val client: RealDebridClient,
) : ProviderPlaybackSource {
    override val provider: ServiceProvider = ServiceProvider.real_debrid

    override fun playableSource(connection: ServiceConnectionRecord, sourceId: String): PlayableSource =
        access.authorized(connection) { token -> client.torrentPlayback(token, sourceId) }

    override fun resolveStream(connection: ServiceConnectionRecord, link: String): ResolvedStream {
        val unrestricted = access.authorized(connection) { token -> client.unrestrictLink(token, link) }
        return ResolvedStream(filename = unrestricted.filename, downloadUrl = unrestricted.download)
    }
}
