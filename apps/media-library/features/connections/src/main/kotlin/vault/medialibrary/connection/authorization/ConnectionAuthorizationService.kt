package vault.medialibrary.connection.authorization

import org.springframework.stereotype.Service
import vault.medialibrary.connection.AccountLimitException
import vault.medialibrary.connection.AuthorizationNotFoundException
import vault.medialibrary.connection.LinkedAccountRepository
import vault.medialibrary.connection.UnsupportedProviderException
import vault.medialibrary.connection.provider.AccountCardinality
import vault.medialibrary.connection.provider.accountCardinality
import vault.medialibrary.connection.provider.indexByProvider
import vault.medialibrary.jooq.enums.ServiceProvider
import java.util.UUID

@Service
internal class ConnectionAuthorizationService(
    handlers: List<ProviderAuthorizationHandler>,
    private val attempts: AccountAuthorizationRepository,
    private val accounts: LinkedAccountRepository,
) {
    private val handlersByProvider = indexByProvider(handlers) { it.provider }

    fun start(userId: UUID, provider: ServiceProvider, connectionId: UUID?): ConnectionAuthorization.Pending {
        val handler = handlersByProvider[provider] ?: throw UnsupportedProviderException(provider)
        if (connectionId != null) {
            return handler.start(userId, accounts.reconnectTarget(userId, provider, connectionId))
        }
        if (provider.accountCardinality == AccountCardinality.SINGLE && accounts.hasAccount(userId, provider)) {
            throw AccountLimitException()
        }
        return handler.start(userId)
    }

    fun find(userId: UUID, id: UUID): ConnectionAuthorization =
        handler(userId, id)?.find(userId, id) ?: throw AuthorizationNotFoundException()

    fun complete(userId: UUID, id: UUID): ConnectionAuthorization =
        handler(userId, id)?.complete(userId, id) ?: throw AuthorizationNotFoundException()

    fun cancel(userId: UUID, id: UUID) {
        handler(userId, id)?.cancel(userId, id)
    }

    private fun handler(userId: UUID, id: UUID) = attempts.providerFor(userId, id)?.let(handlersByProvider::get)
}
