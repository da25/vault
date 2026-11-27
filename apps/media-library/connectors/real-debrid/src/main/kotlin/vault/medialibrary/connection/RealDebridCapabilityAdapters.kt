package vault.medialibrary.connection

import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Component
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.jooq.tables.records.ServiceConnectionRecord
import vault.medialibrary.provider.DebridInventoryEntry
import vault.medialibrary.provider.DebridInventoryPage
import vault.medialibrary.provider.PlayableFile
import vault.medialibrary.provider.PlayableSource
import vault.medialibrary.provider.ResolvedStream
import vault.medialibrary.provider.realdebrid.MAX_TORRENT_PAGE_SIZE
import vault.medialibrary.provider.realdebrid.RealDebridClient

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
        val raw = access.authorized(connection) { token -> client.torrents(token, page, limit) }
        logger.atInfo {
            message = "Real-Debrid torrent page read"
            payload = mapOf("connectionId" to connection.id, "page" to page, "entryCount" to raw.entries.size)
        }
        return DebridInventoryPage(
            entries =
            raw.entries.map {
                DebridInventoryEntry(
                    sourceId = it.id,
                    name = it.filename,
                    hash = it.hash,
                    sizeBytes = it.bytes,
                    status = it.status,
                    addedAt = it.added,
                    completedAt = it.ended,
                )
            },
            totalCount = raw.totalCount,
        )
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

    override fun playableSource(connection: ServiceConnectionRecord, sourceId: String): PlayableSource {
        val playback = access.authorized(connection) { token -> client.torrentPlayback(token, sourceId) }
        return PlayableSource(
            files = playback.files.map { PlayableFile(it.id, it.path, it.bytes, it.selected) },
            links = playback.links,
        )
    }

    override fun resolveStream(connection: ServiceConnectionRecord, link: String): ResolvedStream {
        val unrestricted = access.authorized(connection) { token -> client.unrestrictLink(token, link) }
        return ResolvedStream(filename = unrestricted.filename, downloadUrl = unrestricted.download)
    }
}
