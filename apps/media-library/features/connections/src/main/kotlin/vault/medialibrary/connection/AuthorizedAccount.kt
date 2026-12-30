package vault.medialibrary.connection

import java.util.UUID

@JvmInline
value class OwnerId(val value: UUID)

@JvmInline
value class LinkedAccountId(val value: UUID)

/** Ownership- and credential-generation-fenced handle to a user's service connection. */
data class AuthorizedAccount(
    val owner: OwnerId,
    val account: LinkedAccountId,
    val authorizationGeneration: UUID,
)
