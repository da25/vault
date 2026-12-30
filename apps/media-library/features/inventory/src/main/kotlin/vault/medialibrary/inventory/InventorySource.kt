package vault.medialibrary.inventory

import org.springframework.stereotype.Component
import vault.medialibrary.connection.ConnectionNotFoundException
import vault.medialibrary.connection.LinkedAccount
import vault.medialibrary.connection.LinkedAccountRepository
import vault.medialibrary.connection.provider.indexByProvider
import vault.medialibrary.connection.resolveConnection
import vault.medialibrary.jooq.enums.ServiceProvider
import java.util.UUID

/** Pull capability: lists paginated inventory entries from a connected debrid account. */
interface InventorySource {
    fun listPage(
        userId: UUID,
        connectionId: UUID,
        page: Int,
        limit: Int,
        authorizationGeneration: UUID? = null,
    ): InventoryPage
}

/** Provider-specific implementation of [InventorySource], receiving an ownership- and generation-fenced connection. */
interface ProviderInventorySource {
    val provider: ServiceProvider

    fun listPage(connection: LinkedAccount, page: Int, limit: Int): InventoryPage
}

@Component
class RoutingInventorySource(
    private val connections: LinkedAccountRepository,
    sources: List<ProviderInventorySource>,
) : InventorySource {
    private val byProvider = indexByProvider(sources) { it.provider }

    override fun listPage(
        userId: UUID,
        connectionId: UUID,
        page: Int,
        limit: Int,
        authorizationGeneration: UUID?,
    ): InventoryPage {
        val connection = resolveConnection(connections, userId, connectionId, authorizationGeneration)
        val adapter = byProvider[connection.provider] ?: throw ConnectionNotFoundException()
        return adapter.listPage(connection, page, limit)
    }
}
