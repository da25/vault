package vault.medialibrary.connection

import java.util.UUID

fun resolveConnection(
    connections: LinkedAccountRepository,
    userId: UUID,
    connectionId: UUID,
    authorizationGeneration: UUID?,
): LinkedAccount {
    val connection = connections.findOwned(userId, connectionId) ?: throw ConnectionNotFoundException()
    if (authorizationGeneration != null && connection.authorizationGeneration != authorizationGeneration) {
        throw ConnectionReauthorizationRequiredException()
    }
    return connection
}

fun resolveConnection(connections: LinkedAccountRepository, ref: AuthorizedAccount): LinkedAccount =
    resolveConnection(connections, ref.owner.value, ref.account.value, ref.authorizationGeneration)
