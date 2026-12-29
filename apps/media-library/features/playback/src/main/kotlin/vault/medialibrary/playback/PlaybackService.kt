package vault.medialibrary.playback

import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Service
import vault.medialibrary.PlayableFile
import vault.medialibrary.PlaybackCheckin
import vault.medialibrary.connection.PlaybackSource
import java.net.URI
import java.time.Clock
import java.util.UUID

private val logger = KotlinLogging.logger {}

@Service
class PlaybackService(
    private val repository: PlaybackRepository,
    private val source: PlaybackSource,
    private val tickets: PlaybackTicketService,
    private val settings: PlaybackSettings,
    private val checkin: ObjectProvider<PlaybackCheckin>,
) {
    fun resolve(userId: UUID, entryId: UUID, intent: PlaybackIntent = PlaybackIntent.PLAY): Playback {
        val entry = repository.findOwnedEntry(userId, entryId) ?: throw PlaybackEntryNotFound()
        val playback = source.playableSource(entry.connection, entry.sourceId)
        val selected = playback.files.filter { it.selected }
        if (selected.size != playback.links.size) {
            throw PlaybackUnavailable("Debrid provider did not provide a link for each selected file")
        }
        val videos = selected.zip(playback.links).filter { (file, _) -> isVideo(file) }
        if (videos.isEmpty()) {
            throw PlaybackUnavailable("No selected video was found in this debrid entry")
        }
        val (chosenFile, link) = videos.maxBy { (file, _) -> file.bytes }
        val resolved = source.resolveStream(entry.connection, link)
        if (selected.size > 1 && basename(chosenFile.path) != resolved.filename) {
            throw PlaybackUnavailable("Debrid provider returned a link for a different file")
        }
        ensureActive(entry)
        val streamTicket = tickets.issueStream(entry, resolved.downloadUrl)
        val expiresAt = Clock.systemUTC().instant().plus(settings.ticketLifetime)
        logger.atInfo {
            message = "Playback stream issued"
            payload = mapOf("entryId" to entry.id, "intent" to intent.name)
        }
        if (intent == PlaybackIntent.PLAY) {
            checkin.ifAvailable?.recordMovieCheckin(userId, entry.mediaId)
        }
        return Playback(
            streamUrl = URI.create("${PlaybackController.STREAMS_PATH}/$streamTicket"),
            expiresAt = expiresAt,
        )
    }

    fun resolveStream(ticket: String): URI {
        val payload = tickets.validateStream(ticket)
        if (!repository.isActive(payload.entryId, payload.connectionId, payload.authorizationGeneration)) {
            throw InvalidPlaybackTicket()
        }
        return URI.create(payload.url)
    }

    private fun ensureActive(entry: PlayableEntry) {
        if (!repository.isActive(entry.id, entry.connection.connectionId, entry.connection.authorizationGeneration)) {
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
