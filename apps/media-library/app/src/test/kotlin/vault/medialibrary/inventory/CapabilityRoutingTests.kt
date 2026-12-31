package vault.medialibrary.inventory

import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import vault.medialibrary.connection.ConnectionNotFoundException
import vault.medialibrary.connection.ConnectionReauthorizationRequiredException
import vault.medialibrary.connection.LinkedAccount
import vault.medialibrary.connection.LinkedAccountRepository
import vault.medialibrary.connection.authorization.ProviderAuthorizationHandler
import vault.medialibrary.connection.provider.ProviderCapability
import vault.medialibrary.identification.evidence.ProviderSourceDetailsReader
import vault.medialibrary.integrations.InstalledServices
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.simkl.SimklProperties
import java.util.UUID
import kotlin.test.assertFailsWith

internal class CapabilityRoutingTests {
    @Test
    fun `a second inventory provider needs evidence but need not offer playback`() {
        val service = ServiceProvider.simkl
        val inventory = listOf(stubAdapter(service))
        val reader = mockk<ProviderSourceDetailsReader>()
        every { reader.provider } returns service
        assertFailsWith<IllegalStateException> {
            InstalledServices(inventory, emptyList(), emptyList(), SimklProperties(), emptyList())
        }
        assertFailsWith<IllegalStateException> {
            InstalledServices(inventory, listOf(reader), emptyList(), SimklProperties(), emptyList())
        }
        val handler = mockk<ProviderAuthorizationHandler>()
        every { handler.provider } returns service
        val installed = InstalledServices(inventory, listOf(reader), emptyList(), SimklProperties(), listOf(handler))
        assertThat(installed.capabilities(service)).containsExactly(ProviderCapability.INVENTORY)
        assertThat(installed.capabilities(ServiceProvider.real_debrid)).isEmpty()
    }

    @Test
    fun `router dispatches to the adapter matching the connection provider with the loaded record`() {
        val userId = UUID.randomUUID()
        val connectionId = UUID.randomUUID()
        val generation = UUID.randomUUID()
        val connections = mockk<LinkedAccountRepository>()
        val record =
            LinkedAccount(
                provider = ServiceProvider.real_debrid,
                authorizationGeneration = generation,
                id = connectionId,
                userId = userId,
                externalAccountId = "42",
                credentials = byteArrayOf(1),
            )
        every { connections.findOwned(userId, connectionId) } returns record

        val expected = InventoryPage(entries = emptyList(), totalCount = 0)
        var received: LinkedAccount? = null
        val adapter =
            object : ProviderInventorySource {
                override val provider: ServiceProvider = ServiceProvider.real_debrid

                override fun listPage(connection: LinkedAccount, page: Int, limit: Int): InventoryPage {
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
        val connections = mockk<LinkedAccountRepository>()
        val record =
            LinkedAccount(
                provider = ServiceProvider.real_debrid,
                authorizationGeneration = UUID.randomUUID(),
                id = connectionId,
                userId = userId,
                externalAccountId = "42",
                credentials = byteArrayOf(1),
            )
        every { connections.findOwned(userId, connectionId) } returns record

        val router = RoutingInventorySource(connections, listOf(stubAdapter(ServiceProvider.real_debrid)))
        assertFailsWith<ConnectionReauthorizationRequiredException> {
            router.listPage(userId, connectionId, page = 1, limit = 10, authorizationGeneration = UUID.randomUUID())
        }
    }

    @Test
    fun `router fails fast at startup if two adapters claim the same provider`() {
        val connections = mockk<LinkedAccountRepository>()
        val first = stubAdapter(ServiceProvider.real_debrid)
        val second = stubAdapter(ServiceProvider.real_debrid)

        assertFailsWith<IllegalStateException> {
            RoutingInventorySource(connections, listOf(first, second))
        }
    }

    @Test
    fun `router rejects unknown connections with ConnectionNotFoundException`() {
        val connections = mockk<LinkedAccountRepository>()
        val userId = UUID.randomUUID()
        val connectionId = UUID.randomUUID()
        every { connections.findOwned(userId, connectionId) } returns null

        val router = RoutingInventorySource(connections, listOf(stubAdapter(ServiceProvider.real_debrid)))
        assertFailsWith<ConnectionNotFoundException> {
            router.listPage(userId, connectionId, page = 1, limit = 10)
        }
    }

    private fun stubAdapter(provider: ServiceProvider) = object : ProviderInventorySource {
        override val provider: ServiceProvider = provider

        override fun listPage(connection: LinkedAccount, page: Int, limit: Int): InventoryPage =
            InventoryPage(emptyList(), 0)
    }
}
