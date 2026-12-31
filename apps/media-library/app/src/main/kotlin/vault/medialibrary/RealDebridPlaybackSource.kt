package vault.medialibrary.integrations.realdebrid

import org.springframework.stereotype.Component
import vault.medialibrary.connection.AuthorizedAccount
import vault.medialibrary.connection.LinkedAccountRepository
import vault.medialibrary.connection.resolveConnection
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.playback.PlaybackSource
import vault.medialibrary.playback.PlaybackUnavailableException
import vault.medialibrary.playback.selection.VideoSelection
import vault.medialibrary.realdebrid.RealDebridAccess
import vault.medialibrary.realdebrid.client.RealDebridClient
import vault.medialibrary.realdebrid.client.TorrentFile
import java.net.URI

@Component
internal class RealDebridPlaybackSource(
    private val connections: LinkedAccountRepository,
    private val access: RealDebridAccess,
    private val client: RealDebridClient,
    private val videos: VideoSelection,
) : PlaybackSource {
    override val provider = ServiceProvider.real_debrid

    override fun resolve(account: AuthorizedAccount, sourceId: String): URI {
        val torrent = access.authorized(resolveConnection(connections, account)) { token ->
            client.torrentPlayback(token, sourceId)
        }
        val selected = torrent.files.filter { it.selected }
        if (selected.size != torrent.links.size) {
            throw PlaybackUnavailableException("Real-Debrid did not provide a link for each selected file")
        }
        val index = videos.largestIndex(selected, TorrentFile::path, TorrentFile::bytes)
        val file = selected[index]
        val link = torrent.links[index]
        // Reload the same grant, including any refreshed credentials, before unrestricting the link.
        val stream = access.authorized(resolveConnection(connections, account)) { token ->
            client.unrestrictLink(token, link)
        }
        if (selected.size > 1 && file.path.substringAfterLast('/') != stream.filename) {
            throw PlaybackUnavailableException("Provider returned a link for a different file")
        }
        return URI.create(stream.download)
    }
}
