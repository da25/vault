package vault.medialibrary.watchlist.simkl

import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import vault.medialibrary.CredentialCodec
import vault.medialibrary.connection.ConnectionBusy
import vault.medialibrary.connection.ConnectionRepository
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.jooq.tables.records.ServiceConnectionRecord
import vault.medialibrary.simkl.SimklOAuthClient
import vault.medialibrary.simkl.SimklOAuthRejectedException
import vault.medialibrary.simkl.SimklSettings
import vault.medialibrary.simkl.SimklTokenResponse
import vault.medialibrary.simkl.SimklUpstreamException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

internal class SimklConnectionServiceTests {
    private val now = Instant.parse("2026-12-25T10:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val userId = UUID.randomUUID()
    private val connectionId = UUID.randomUUID()
    private val generation = UUID.randomUUID()
    private val settings = SimklSettings(clientId = "cid")

    private val connections = mockk<ConnectionRepository>()
    private val codec = mockk<CredentialCodec>()
    private val oauth = mockk<SimklOAuthClient>()
    private val service = SimklConnectionService(connections, codec, oauth, settings, clock)

    private fun connectionRecord(bytes: ByteArray = byteArrayOf(1, 2, 3)): ServiceConnectionRecord =
        ServiceConnectionRecord().apply {
            id = connectionId
            userId = this@SimklConnectionServiceTests.userId
            provider = ServiceProvider.simkl
            externalAccountId = "9343479"
            credentials = bytes
            authorizationGeneration = generation
            reauthorizationRequired = false
        }

    @Test
    fun `getValidConnection returns fresh token without refreshing`() {
        val row = connectionRecord()
        every { oauth.isConfigured() } returns true
        every { connections.findByUserAndProvider(userId, ServiceProvider.simkl) } returns row
        every { codec.decode(row.credentials!!, SimklStoredToken::class.java, any()) } returns
            SimklStoredToken("access-1", "refresh-1", "media:read", now.plusSeconds(172_800), "Dost")

        val active = service.getValidConnection(userId)

        assertThat(active).isNotNull
        assertThat(active!!.credentials.accessToken).isEqualTo("access-1")
        assertThat(active.displayName).isEqualTo("Dost")
        verify(exactly = 0) { connections.claimRefresh(any()) }
    }

    @Test
    fun `refresh rejection marks reauthorization required and releases lease`() {
        val row = connectionRecord()
        every { oauth.isConfigured() } returns true
        every { connections.findByUserAndProvider(userId, ServiceProvider.simkl) } returns row
        every { codec.decode(row.credentials!!, SimklStoredToken::class.java, any()) } returns
            SimklStoredToken("expired", "bad-refresh", "media:read", now.minusSeconds(60), "Dost")
        every { connections.claimRefresh(row) } returns row
        every { oauth.refreshToken("bad-refresh") } throws SimklOAuthRejectedException("invalid_grant")
        justRun { connections.markReauthorizationRequired(userId, connectionId, generation) }
        justRun { connections.releaseRefresh(row) }

        val active = service.getValidConnection(userId)

        assertThat(active).isNull()
        verify(exactly = 1) { connections.markReauthorizationRequired(userId, connectionId, generation) }
        verify(exactly = 1) { connections.releaseRefresh(row) }
        verify(exactly = 0) { connections.deleteOwned(any(), any()) }
    }

    @Test
    fun `transient refresh failure rethrows and releases lease without revoking connection`() {
        val row = connectionRecord()
        every { oauth.isConfigured() } returns true
        every { connections.findByUserAndProvider(userId, ServiceProvider.simkl) } returns row
        every { codec.decode(row.credentials!!, SimklStoredToken::class.java, any()) } returns
            SimklStoredToken("expired", "refresh-1", "media:read", now.minusSeconds(60), "Dost")
        every { connections.claimRefresh(row) } returns row
        every { oauth.refreshToken("refresh-1") } throws SimklUpstreamException("timeout")
        justRun { connections.releaseRefresh(row) }

        assertThrows<SimklUpstreamException> {
            service.getValidConnection(userId)
        }
        verify(exactly = 1) { connections.releaseRefresh(row) }
        verify(exactly = 0) { connections.markReauthorizationRequired(any(), any(), any()) }
    }

    @Test
    fun `lost refresh lease without rotation throws ConnectionBusy`() {
        val row = connectionRecord()
        every { oauth.isConfigured() } returns true
        every { connections.findByUserAndProvider(userId, ServiceProvider.simkl) } returns row
        every { codec.decode(row.credentials!!, SimklStoredToken::class.java, any()) } returns
            SimklStoredToken("expired", "refresh-1", "media:read", now.minusSeconds(60), "Dost")
        every { connections.claimRefresh(row) } returns null
        every { connections.findOwned(userId, connectionId) } returns row

        assertThrows<ConnectionBusy> {
            service.getValidConnection(userId)
        }
    }

    @Test
    fun `successful refresh rotates ciphertext and saves refreshed credentials`() {
        val row = connectionRecord()
        val rotatedBytes = byteArrayOf(9, 8, 7)
        every { oauth.isConfigured() } returns true
        every { connections.findByUserAndProvider(userId, ServiceProvider.simkl) } returns row
        every { codec.decode(row.credentials!!, SimklStoredToken::class.java, any()) } returns
            SimklStoredToken("expired", "refresh-1", "media:read", now.minusSeconds(60), "Dost")
        every { connections.claimRefresh(row) } returns row
        every { oauth.refreshToken("refresh-1") } returns
            SimklTokenResponse("access-2", "refresh-2", 604_800L, "media:read")
        every { codec.encode(any<SimklStoredToken>(), any()) } returns rotatedBytes
        justRun { connections.saveRefreshed(row, rotatedBytes) }

        val active = service.getValidConnection(userId)

        assertThat(active).isNotNull
        assertThat(active!!.credentials.accessToken).isEqualTo("access-2")
        verify(exactly = 1) { connections.saveRefreshed(row, rotatedBytes) }
    }
}
