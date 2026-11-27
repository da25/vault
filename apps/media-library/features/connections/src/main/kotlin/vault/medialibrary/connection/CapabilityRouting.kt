package vault.medialibrary.connection

import org.springframework.context.annotation.Primary
import org.springframework.stereotype.Component
import tools.jackson.databind.JsonNode
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.jooq.tables.records.ServiceConnectionRecord
import vault.medialibrary.provider.DebridInventoryPage
import vault.medialibrary.provider.PlayableSource
import vault.medialibrary.provider.ResolvedStream
import java.util.UUID

private fun <T> indexByProvider(adapters: List<T>, providerOf: (T) -> ServiceProvider): Map<ServiceProvider, T> {
    val indexed = linkedMapOf<ServiceProvider, T>()
    for (adapter in adapters) {
        val key = providerOf(adapter)
        check(indexed.put(key, adapter) == null) { "Duplicate capability adapter registered for provider $key" }
    }
    return indexed
}

private fun resolveConnection(
    connections: ConnectionRepository,
    userId: UUID,
    connectionId: UUID,
    authorizationGeneration: UUID?,
): ServiceConnectionRecord {
    val connection = connections.findOwned(userId, connectionId) ?: throw ConnectionNotFound()
    if (authorizationGeneration != null && connection.authorizationGeneration != authorizationGeneration) {
        throw ConnectionReauthorizationRequired()
    }
    return connection
}

@Primary
@Component
internal class RoutingInventorySource(
    private val connections: ConnectionRepository,
    sources: List<ProviderInventorySource>,
) : InventorySource {
    private val byProvider = indexByProvider(sources) { it.provider }

    override fun listPage(
        userId: UUID,
        connectionId: UUID,
        page: Int,
        limit: Int,
        authorizationGeneration: UUID?,
    ): DebridInventoryPage {
        val connection = resolveConnection(connections, userId, connectionId, authorizationGeneration)
        val adapter = byProvider[connection.provider] ?: throw ConnectionNotFound()
        return adapter.listPage(connection, page, limit)
    }
}

@Primary
@Component
internal class RoutingSourceDetailsReader(
    private val connections: ConnectionRepository,
    readers: List<ProviderSourceDetailsReader>,
) : SourceDetailsReader {
    private val byProvider = indexByProvider(readers) { it.provider }

    override fun readDetails(
        userId: UUID,
        connectionId: UUID,
        authorizationGeneration: UUID,
        sourceId: String,
    ): JsonNode {
        val connection = resolveConnection(connections, userId, connectionId, authorizationGeneration)
        val adapter = byProvider[connection.provider] ?: throw ConnectionNotFound()
        return adapter.readDetails(connection, sourceId)
    }
}

@Primary
@Component
internal class RoutingPlaybackSource(
    private val connections: ConnectionRepository,
    sources: List<ProviderPlaybackSource>,
) : PlaybackSource {
    private val byProvider = indexByProvider(sources) { it.provider }

    override fun playableSource(
        userId: UUID,
        connectionId: UUID,
        authorizationGeneration: UUID,
        sourceId: String,
    ): PlayableSource {
        val connection = resolveConnection(connections, userId, connectionId, authorizationGeneration)
        val adapter = byProvider[connection.provider] ?: throw ConnectionNotFound()
        return adapter.playableSource(connection, sourceId)
    }

    override fun resolveStream(
        userId: UUID,
        connectionId: UUID,
        authorizationGeneration: UUID,
        link: String,
    ): ResolvedStream {
        val connection = resolveConnection(connections, userId, connectionId, authorizationGeneration)
        val adapter = byProvider[connection.provider] ?: throw ConnectionNotFound()
        return adapter.resolveStream(connection, link)
    }
}
