package vault.medialibrary.playback

import org.springframework.stereotype.Component
import vault.medialibrary.CredentialCodec
import java.time.Clock
import java.time.Instant
import java.util.Base64
import java.util.UUID

data class PlaybackTicketPayload(
    val entryId: UUID,
    val connectionId: UUID,
    val authorizationGeneration: UUID,
    val url: String,
    val expiresAt: Instant,
)

/** Stateless AES-GCM playback stream tickets so stream URLs work across multi-instance deployments. */
@Component
class PlaybackTicketService(
    private val codec: CredentialCodec,
    private val settings: PlaybackSettings,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder = Base64.getUrlDecoder()

    fun issueStream(entry: PlayableEntry, url: String): String {
        val payload =
            PlaybackTicketPayload(
                entryId = entry.id,
                connectionId = entry.connection.connectionId,
                authorizationGeneration = entry.connection.authorizationGeneration,
                url = url,
                expiresAt = clock.instant().plus(settings.ticketLifetime),
            )
        return encoder.encodeToString(codec.encode(payload, STREAM_AAD))
    }

    fun validateStream(ticket: String): PlaybackTicketPayload {
        if (ticket.isBlank() || ticket.length > settings.maxTicketLength) {
            throw InvalidPlaybackTicket()
        }
        val payload =
            try {
                codec.decode(
                    decoder.decode(ticket),
                    PlaybackTicketPayload::class.java,
                    STREAM_AAD,
                )
            } catch (_: Exception) {
                throw InvalidPlaybackTicket()
            }
        if (!payload.expiresAt.isAfter(clock.instant())) {
            throw InvalidPlaybackTicket()
        }
        return payload
    }

    private companion object {
        val STREAM_AAD: ByteArray = "STREAM".toByteArray()
    }
}
