package vault.medialibrary

import java.util.UUID

/** Ownership- and credential-generation-fenced handle to a user's service connection. */
data class ConnectionRef(
    val userId: UUID,
    val connectionId: UUID,
    val authorizationGeneration: UUID,
)
