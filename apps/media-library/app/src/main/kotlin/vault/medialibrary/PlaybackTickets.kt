package vault.medialibrary.playback.ticket

import org.springframework.stereotype.Component
import vault.medialibrary.connection.AuthorizedAccount
import vault.medialibrary.crypto.EncryptedJson
import vault.medialibrary.crypto.EncryptionContext
import vault.medialibrary.crypto.UnreadablePayloadException
import vault.medialibrary.playback.PlaybackProperties
import vault.medialibrary.playback.PlaybackUnavailableException
import java.net.URI
import java.time.Clock
import java.time.Instant
import java.util.Base64
import java.util.UUID

private val streamContext = EncryptionContext("STREAM")

class InvalidPlaybackTicketException : RuntimeException("Playback link expired or invalid")

// These values contain bearer credentials. Keep them out of generated string representations.
class PlaybackTicket(
    val token: String,
    val expiresAt: Instant,
)

class StreamGrant(
    val copyId: UUID,
    val account: AuthorizedAccount,
    val target: URI,
    val expiresAt: Instant,
)

@Component
class PlaybackTickets(
    private val codec: EncryptedJson,
    private val settings: PlaybackProperties,
    private val clock: Clock,
) {
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder = Base64.getUrlDecoder()

    fun issue(copyId: UUID, account: AuthorizedAccount, target: URI): PlaybackTicket {
        if (target.scheme != "https" || target.host.isNullOrBlank() || target.userInfo != null) {
            throw PlaybackUnavailableException("Provider returned an invalid playback link")
        }
        val grant = StreamGrant(copyId, account, target, clock.instant().plus(settings.ticketLifetime))
        val token = encoder.encodeToString(codec.encrypt(grant, streamContext))
        if (token.length > settings.maxTicketLength) {
            throw PlaybackUnavailableException("Stream URL exceeds the supported ticket size")
        }
        return PlaybackTicket(token, grant.expiresAt)
    }

    fun validate(token: String): StreamGrant {
        if (token.isBlank() || token.length > settings.maxTicketLength) {
            throw InvalidPlaybackTicketException()
        }
        val bytes = try {
            decoder.decode(token)
        } catch (_: IllegalArgumentException) {
            throw InvalidPlaybackTicketException()
        }
        val grant = try {
            codec.decrypt<StreamGrant>(bytes, streamContext)
        } catch (_: UnreadablePayloadException) {
            throw InvalidPlaybackTicketException()
        }
        if (!grant.expiresAt.isAfter(clock.instant())) {
            throw InvalidPlaybackTicketException()
        }
        return grant
    }
}
