package vault.medialibrary.playback

import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Service
import org.springframework.web.client.RestClientException
import vault.medialibrary.connection.PlaybackSource
import vault.medialibrary.provider.DebridProviderFailure
import vault.medialibrary.provider.PlayableFile
import java.net.URI
import java.util.UUID

private val logger = KotlinLogging.logger {}

@Service
class PlaybackService(
    private val repository: PlaybackRepository,
    private val source: PlaybackSource,
    private val tickets: PlaybackTicketService,
    private val settings: PlaybackSettings,
) {
    fun entrySizes(userId: UUID, mediaId: UUID): List<EntrySize> {
        val entries = repository.findOwnedMediaEntries(userId, mediaId)
        val sizes =
            entries.map { entry ->
                val bytes =
                    try {
                        val playback =
                            source.playableSource(
                                entry.userId,
                                entry.connectionId,
                                entry.authorizationGeneration,
                                entry.sourceId,
                            )
                        val videos = playback.files.filter(::isVideo)
                        if (videos.size == 1) {
                            videos.first().bytes
                        } else {
                            null
                        }
                    } catch (error: Exception) {
                        if (error is RestClientException || error is DebridProviderFailure) {
                            logger.atWarn {
                                message = "Entry video size unavailable"
                                payload = mapOf("entryId" to entry.id, "failureType" to error.javaClass.simpleName)
                            }
                            null
                        } else {
                            throw error
                        }
                    }
                EntrySize(entryId = entry.id, bytes = bytes)
            }
        return sizes
    }

    fun resolve(userId: UUID, entryId: UUID, fileId: Int?): PlayResult {
        val entry = repository.findOwnedEntry(userId, entryId) ?: throw PlaybackEntryNotFound()
        val playback =
            source.playableSource(
                entry.userId,
                entry.connectionId,
                entry.authorizationGeneration,
                entry.sourceId,
            )
        val selected = playback.files.filter { it.selected }
        if (selected.size != playback.links.size) {
            throw PlaybackUnavailable("Debrid provider did not provide a link for each selected file")
        }
        val videos = selected.zip(playback.links).filter { (file, _) -> isVideo(file) }
        if (videos.isEmpty()) {
            throw PlaybackUnavailable("No selected video was found in this debrid entry")
        }
        if (fileId == null && videos.size > 1) {
            ensureActive(entry)
            return PlayResult.ChooseFile(
                files = videos.map { (file, _) -> FileChoice(id = file.id, path = file.path, bytes = file.bytes) },
            )
        }
        val (chosenFile, link) =
            if (fileId == null) {
                videos.first()
            } else {
                videos.firstOrNull { (file, _) -> file.id == fileId }
                    ?: throw PlaybackUnavailable("That file is no longer available in this debrid entry")
            }
        val resolved =
            source.resolveStream(
                entry.userId,
                entry.connectionId,
                entry.authorizationGeneration,
                link,
            )
        if (selected.size > 1 && basename(chosenFile.path) != resolved.filename) {
            throw PlaybackUnavailable("Debrid provider returned a link for a different file")
        }
        ensureActive(entry)
        val playlistTicket = tickets.issue(entry, TicketPurpose.PLAYLIST, resolved.downloadUrl)
        val streamTicket = tickets.issue(entry, TicketPurpose.STREAM, resolved.downloadUrl)
        logger.atInfo {
            message = "Playback links issued"
            payload = mapOf("entryId" to entry.id)
        }
        return PlayResult.Ready(
            playlistUrl = "${PlaybackController.PLAYLISTS_PATH}/$playlistTicket.m3u8",
            streamUrl = "${PlaybackController.STREAMS_PATH}/$streamTicket",
        )
    }

    fun renderPlaylist(ticket: String, origin: String): String {
        val payload = tickets.validate(TicketPurpose.PLAYLIST, ticket)
        if (!repository.isActive(payload.entryId, payload.connectionId, payload.authorizationGeneration)) {
            throw InvalidPlaybackTicket()
        }
        val streamTicket = tickets.issueStreamFrom(payload)
        // M3U uses one line per title; forbid embedded playlist directives through a title newline.
        val title = payload.title.lineSequence().joinToString(" ")
        return "#EXTM3U\n#EXTINF:-1,$title\n$origin${PlaybackController.STREAMS_PATH}/$streamTicket\n"
    }

    fun resolveStream(ticket: String): URI {
        val payload = tickets.validate(TicketPurpose.STREAM, ticket)
        if (!repository.isActive(payload.entryId, payload.connectionId, payload.authorizationGeneration)) {
            throw InvalidPlaybackTicket()
        }
        return URI.create(payload.url)
    }

    private fun ensureActive(entry: PlayableEntry) {
        if (!repository.isActive(entry.id, entry.connectionId, entry.authorizationGeneration)) {
            throw PlaybackEntryNotFound()
        }
    }

    // Recognize a file format; do not guess media identity or exclude names like 'sample'.
    private fun isVideo(file: PlayableFile): Boolean {
        if (!file.selected) {
            return false
        }
        val dot = file.path.lastIndexOf('.')
        if (dot < 0) {
            return false
        }
        return file.path.substring(dot).lowercase() in settings.videoSuffixes
    }

    private fun basename(path: String): String = path.substringAfterLast('/')
}
