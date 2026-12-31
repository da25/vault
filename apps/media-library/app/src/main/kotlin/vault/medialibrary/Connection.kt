package vault.medialibrary.connection

import org.springframework.web.util.UriComponentsBuilder
import vault.medialibrary.jooq.enums.ServiceProvider
import java.net.URI
import java.time.Instant
import java.util.UUID

enum class ConnectionStatus {
    ACTIVE,
    REAUTHORIZATION_REQUIRED,
}

data class Connection(
    val id: UUID,
    val externalAccountId: String,
    val provider: ServiceProvider,
    val status: ConnectionStatus = ConnectionStatus.ACTIVE,
    val lastSyncedAt: Instant? = null,
    val accountUrl: URI? = null,
)

internal fun ServiceProvider.accountUrl(externalAccountId: String): URI = when (this) {
    ServiceProvider.real_debrid -> URI.create("https://real-debrid.com/account")

    ServiceProvider.simkl ->
        UriComponentsBuilder
            .fromUriString("https://simkl.com/{id}/")
            .buildAndExpand(externalAccountId)
            .encode()
            .toUri()
}
