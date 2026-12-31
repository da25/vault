package vault.medialibrary.connection

import org.springframework.stereotype.Service
import vault.medialibrary.connection.provider.indexByProvider
import vault.medialibrary.jooq.enums.ServiceProvider
import java.util.UUID

interface ProviderConnectionRevoker {
    val provider: ServiceProvider

    fun revoke(account: LinkedAccount)
}

@Service
class AccountDisconnectionService(
    private val accounts: LinkedAccountRepository,
    revokers: List<ProviderConnectionRevoker>,
) {
    private val byProvider = indexByProvider(revokers) { it.provider }

    fun disconnect(userId: UUID, accountId: UUID) {
        val account = accounts.findOwned(userId, accountId) ?: throw ConnectionNotFoundException()
        // Keep the remote call outside a transaction. Delete only the grant we attempted to revoke.
        byProvider[account.provider]?.revoke(account)
        accounts.deleteOwned(account)
    }
}
