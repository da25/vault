package vault.medialibrary.playback

import org.springframework.stereotype.Component
import vault.medialibrary.credentials.CredentialCodec
import java.time.Clock
import java.time.Instant
import java.util.Base64
import java.util.UUID

enum class TicketPurpose { PLAYLIST, STREAM }

data class PlaybackTicketPayload(
    val entryId: UUID,
    val connectionId: UUID,
    val authorizationGeneration: UUID,
    val purpose: TicketPurpose,
    val title: String,
    val url: String,
    val expiresAt: Instant,
)

/** Stateless AES-GCM playback tickets so playlist/stream URLs work across multi-instance deployments. */
@Component
class PlaybackTicketService(
    private val codec: CredentialCodec,
    private val settings: PlaybackSettings,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder = Base64.getUrlDecoder()

    fun issue(entry: PlayableEntry, purpose: TicketPurpose, url: String): String {
        val payload =
            PlaybackTicketPayload(
                entryId = entry.id,
                connectionId = entry.connectionId,
                authorizationGeneration = entry.authorizationGeneration,
                purpose = purpose,
                title = entry.name,
                url = url,
                expiresAt = clock.instant().plus(settings.ticketLifetime),
            )
        return encoder.encodeToString(codec.encode(payload, purpose.name.toByteArray()))
    }

    fun issueStreamFrom(playlist: PlaybackTicketPayload): String {
        val payload =
            playlist.copy(
                purpose = TicketPurpose.STREAM,
                expiresAt = clock.instant().plus(settings.ticketLifetime),
            )
        return encoder.encodeToString(codec.encode(payload, TicketPurpose.STREAM.name.toByteArray()))
    }

    fun validate(expected: TicketPurpose, ticket: String): PlaybackTicketPayload {
        if (ticket.isBlank() || ticket.length > settings.maxTicketLength) {
            throw InvalidPlaybackTicket()
        }
        val payload =
            try {
                codec.decode(
                    decoder.decode(ticket),
                    PlaybackTicketPayload::class.java,
                    expected.name.toByteArray(),
                )
            } catch (_: Exception) {
                throw InvalidPlaybackTicket()
            }
        if (payload.purpose != expected || !payload.expiresAt.isAfter(clock.instant())) {
            throw InvalidPlaybackTicket()
        }
        return payload
    }
}
