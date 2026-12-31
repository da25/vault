package vault.medialibrary.playback

import vault.medialibrary.connection.AuthorizedAccount
import vault.medialibrary.jooq.enums.ServiceProvider
import java.net.URI

/** Resolve one copy on demand. Providers own the protocol for obtaining a direct stream. */
interface PlaybackSource {
    val provider: ServiceProvider

    fun resolve(account: AuthorizedAccount, sourceId: String): URI
}

class PlaybackUnavailableException(message: String) : RuntimeException(message)

class PlaybackCopyNotFoundException : RuntimeException("This copy is no longer available")
