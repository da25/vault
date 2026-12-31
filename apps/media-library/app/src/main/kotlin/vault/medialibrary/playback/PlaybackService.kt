package vault.medialibrary.playback

import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Service
import vault.medialibrary.connection.ConnectionReauthorizationRequiredException
import vault.medialibrary.connection.provider.indexByProvider
import vault.medialibrary.playback.query.PlaybackCopy
import vault.medialibrary.playback.query.PlaybackQueries
import vault.medialibrary.playback.ticket.InvalidPlaybackTicketException
import vault.medialibrary.playback.ticket.PlaybackTicket
import vault.medialibrary.playback.ticket.PlaybackTickets
import java.net.URI
import java.util.UUID

private val logger = KotlinLogging.logger {}

enum class PlaybackIntent { PLAY, COPY }

fun interface PlaybackCheckin {
    fun record(userId: UUID, movieId: UUID)
}

@Service
internal class PlaybackService(
    private val checkin: PlaybackCheckin,
    private val copies: PlaybackQueries,
    private val tickets: PlaybackTickets,
    sources: List<PlaybackSource>,
) {
    private val byProvider = indexByProvider(sources) { it.provider }

    fun create(userId: UUID, copyId: UUID, intent: PlaybackIntent): PlaybackTicket {
        val copy = requirePlayable(userId, copyId)
        val source =
            byProvider[copy.provider] ?: throw PlaybackUnavailableException("This account does not support playback")
        val target = source.resolve(copy.account, copy.sourceId)
        // A sync, reconnect or revocation may have completed during provider I/O.
        if (requirePlayable(userId, copyId).account != copy.account) {
            throw PlaybackUnavailableException("The account changed. Select the copy again.")
        }
        val ticket = tickets.issue(copyId, copy.account, target)
        logger.atInfo {
            message = "Playback link issued"
            payload = mapOf("copyId" to copyId)
        }
        if (intent == PlaybackIntent.PLAY) {
            checkin.record(userId, copy.movieId)
        }
        return ticket
    }

    private fun requirePlayable(userId: UUID, copyId: UUID): PlaybackCopy {
        val copy = copies.findOwnedCopy(userId, copyId) ?: throw PlaybackCopyNotFoundException()
        if (copy.reauthorizationRequired) {
            throw ConnectionReauthorizationRequiredException()
        }
        return copy
    }

    fun redeem(token: String): URI {
        val grant = tickets.validate(token)
        val current = copies.findOwnedCopy(grant.account.owner.value, grant.copyId)
        if (current == null || current.reauthorizationRequired || current.account != grant.account) {
            throw InvalidPlaybackTicketException()
        }
        return grant.target
    }
}
