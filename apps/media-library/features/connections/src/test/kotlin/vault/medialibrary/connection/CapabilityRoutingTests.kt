package vault.medialibrary.connection

import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.jooq.tables.records.ServiceConnectionRecord
import vault.medialibrary.provider.DebridInventoryPage
import java.util.UUID
import kotlin.test.assertFailsWith

internal class CapabilityRoutingTests {
    @Test
    fun `router dispatches to the adapter matching the connection provider with the loaded record`() {
        val userId = UUID.randomUUID()
        val connectionId = UUID.randomUUID()
        val generation = UUID.randomUUID()
        val connections = mockk<ConnectionRepository>()
        val record =
            ServiceConnectionRecord().apply {
                provider = ServiceProvider.real_debrid
                authorizationGeneration = generation
            }
        every { connections.findOwned(userId, connectionId) } returns record

        val expected = DebridInventoryPage(entries = emptyList(), totalCount = 0)
        var received: ServiceConnectionRecord? = null
        val adapter =
            object : ProviderInventorySource {
                override val provider: ServiceProvider = ServiceProvider.real_debrid

                override fun listPage(connection: ServiceConnectionRecord, page: Int, limit: Int): DebridInventoryPage {
                    received = connection
                    return expected
                }
            }

        val router = RoutingInventorySource(connections, listOf(adapter))
        assertThat(router.listPage(userId, connectionId, page = 1, limit = 10, authorizationGeneration = generation))
            .isSameAs(expected)
        assertThat(received).isSameAs(record)
    }

    @Test
    fun `router fences stale authorizationGeneration before dispatching`() {
        val userId = UUID.randomUUID()
        val connectionId = UUID.randomUUID()
        val connections = mockk<ConnectionRepository>()
        val record =
            ServiceConnectionRecord().apply {
                provider = ServiceProvider.real_debrid
                authorizationGeneration = UUID.randomUUID()
            }
        every { connections.findOwned(userId, connectionId) } returns record

        val router = RoutingInventorySource(connections, listOf(stubAdapter(ServiceProvider.real_debrid)))
        assertFailsWith<ConnectionReauthorizationRequired> {
            router.listPage(userId, connectionId, page = 1, limit = 10, authorizationGeneration = UUID.randomUUID())
        }
    }

    @Test
    fun `router fails fast at startup if two adapters claim the same provider`() {
        val connections = mockk<ConnectionRepository>()
        val first = stubAdapter(ServiceProvider.real_debrid)
        val second = stubAdapter(ServiceProvider.real_debrid)

        assertFailsWith<IllegalStateException> {
            RoutingInventorySource(connections, listOf(first, second))
        }
    }

    @Test
    fun `router rejects unknown connections with ConnectionNotFound`() {
        val connections = mockk<ConnectionRepository>()
        val userId = UUID.randomUUID()
        val connectionId = UUID.randomUUID()
        every { connections.findOwned(userId, connectionId) } returns null

        val router = RoutingInventorySource(connections, listOf(stubAdapter(ServiceProvider.real_debrid)))
        assertFailsWith<ConnectionNotFound> {
            router.listPage(userId, connectionId, page = 1, limit = 10)
        }
    }

    private fun stubAdapter(provider: ServiceProvider) = object : ProviderInventorySource {
        override val provider: ServiceProvider = provider

        override fun listPage(connection: ServiceConnectionRecord, page: Int, limit: Int): DebridInventoryPage =
            DebridInventoryPage(emptyList(), 0)
    }
}
