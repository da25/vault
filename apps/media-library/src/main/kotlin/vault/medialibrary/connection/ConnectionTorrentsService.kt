package vault.medialibrary.connection

import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Service
import vault.medialibrary.connection.ConnectionBusy
import vault.medialibrary.connection.ConnectionNotFound
import vault.medialibrary.connection.ConnectionReauthorizationRequired
import vault.medialibrary.connection.ConnectionRepository
import vault.medialibrary.credentials.ConnectionCredentials
import vault.medialibrary.credentials.CredentialCodec
import vault.medialibrary.jooq.tables.records.DebridConnectionRecord
import vault.medialibrary.provider.realdebrid.MAX_TORRENT_PAGE_SIZE
import vault.medialibrary.provider.realdebrid.ProviderAuthorizationRejected
import vault.medialibrary.provider.realdebrid.RealDebridClient
import vault.medialibrary.provider.realdebrid.TorrentPage
import java.time.Instant
import java.util.UUID

private val logger = KotlinLogging.logger {}

@Service
class ConnectionTorrentsService(
    private val connections: ConnectionRepository,
    private val codec: CredentialCodec,
    private val provider: RealDebridClient,
) {
    fun torrents(userId: UUID, connectionId: UUID, page: Int, limit: Int): TorrentPage {
        require(page > 0) { "page must be positive" }
        require(limit in 1..MAX_TORRENT_PAGE_SIZE) { "limit must be in 1..$MAX_TORRENT_PAGE_SIZE" }
        val connection = connections.findOwned(userId, connectionId) ?: throw ConnectionNotFound()
        val credentials = codec.decode(requireNotNull(connection.credentials), ConnectionCredentials::class.java)
        val result = if (!credentials.expiresAt.isAfter(Instant.now())) {
            fetch(refresh(connection), page, limit)
        } else {
            try {
                provider.torrents(credentials.tokens.accessToken, page, limit)
            } catch (_: ProviderAuthorizationRejected) {
                // The provider may invalidate an access token before its advertised expiry.
                fetch(refresh(connection), page, limit)
            }
        }
        logger.atInfo {
            message = "Real-Debrid torrent page read"
            payload = mapOf("connectionId" to connectionId, "page" to page, "entryCount" to result.entries.size)
        }
        return result
    }

    private fun fetch(credentials: ConnectionCredentials, page: Int, limit: Int): TorrentPage = try {
        provider.torrents(credentials.tokens.accessToken, page, limit)
    } catch (_: ProviderAuthorizationRejected) {
        throw ConnectionReauthorizationRequired()
    }

    private fun refresh(connection: DebridConnectionRecord): ConnectionCredentials {
        val claim = connections.claimRefresh(connection) ?: throw ConnectionBusy()
        try {
            val old = codec.decode(requireNotNull(claim.credentials), ConnectionCredentials::class.java)
            val tokens = try {
                provider.refresh(old.client, old.tokens.refreshToken)
            } catch (_: ProviderAuthorizationRejected) {
                throw ConnectionReauthorizationRequired()
            }
            val refreshed = ConnectionCredentials(old.client, tokens, Instant.now().plusSeconds(tokens.expiresIn))
            connections.saveRefreshed(claim, codec.encode(refreshed))
            logger.atInfo {
                message = "Real-Debrid credentials refreshed"
                payload = mapOf("connectionId" to connection.id)
            }
            return refreshed
        } catch (error: Exception) {
            logger.atWarn {
                message = "Real-Debrid credential refresh failed"
                payload = mapOf("connectionId" to connection.id, "failureType" to error.javaClass.simpleName)
            }
            throw error
        } finally {
            connections.releaseRefresh(claim)
        }
    }
}
