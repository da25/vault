package vault.medialibrary.playback

import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Service
import vault.medialibrary.connection.PlaybackSource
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
        val (chosenFile, link) =
            if (fileId == null) {
                videos.maxBy { (file, _) -> file.bytes }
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
        val streamTicket = tickets.issueStream(entry, resolved.downloadUrl)
        logger.atInfo {
            message = "Playback stream issued"
            payload = mapOf("entryId" to entry.id)
        }
        return PlayResult(streamUrl = "${PlaybackController.STREAMS_PATH}/$streamTicket")
    }

    fun resolveStream(ticket: String): URI {
        val payload = tickets.validateStream(ticket)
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
