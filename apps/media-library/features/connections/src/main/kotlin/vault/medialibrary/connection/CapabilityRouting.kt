package vault.medialibrary.connection

import org.springframework.context.annotation.Primary
import org.springframework.stereotype.Component
import tools.jackson.databind.JsonNode
import vault.medialibrary.ConnectionRef
import vault.medialibrary.DebridInventoryPage
import vault.medialibrary.PlayableSource
import vault.medialibrary.ResolvedStream
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.jooq.tables.records.ServiceConnectionRecord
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

private fun resolveConnection(connections: ConnectionRepository, ref: ConnectionRef): ServiceConnectionRecord =
    resolveConnection(connections, ref.userId, ref.connectionId, ref.authorizationGeneration)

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

    override fun readDetails(connection: ConnectionRef, sourceId: String): JsonNode {
        val record = resolveConnection(connections, connection)
        val adapter = byProvider[record.provider] ?: throw ConnectionNotFound()
        return adapter.readDetails(record, sourceId)
    }
}

@Primary
@Component
internal class RoutingPlaybackSource(
    private val connections: ConnectionRepository,
    sources: List<ProviderPlaybackSource>,
) : PlaybackSource {
    private val byProvider = indexByProvider(sources) { it.provider }

    override fun playableSource(connection: ConnectionRef, sourceId: String): PlayableSource {
        val record = resolveConnection(connections, connection)
        val adapter = byProvider[record.provider] ?: throw ConnectionNotFound()
        return adapter.playableSource(record, sourceId)
    }

    override fun resolveStream(connection: ConnectionRef, link: String): ResolvedStream {
        val record = resolveConnection(connections, connection)
        val adapter = byProvider[record.provider] ?: throw ConnectionNotFound()
        return adapter.resolveStream(record, link)
    }
}
