package vault.medialibrary.integrations.simkl

import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import vault.medialibrary.connection.ConnectionBusyException
import vault.medialibrary.connection.LinkedAccount
import vault.medialibrary.connection.LinkedAccountRepository
import vault.medialibrary.crypto.EncryptedJson
import vault.medialibrary.crypto.EncryptionContext
import vault.medialibrary.crypto.UnreadablePayloadException
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.simkl.SimklOAuthRejectedException
import vault.medialibrary.simkl.SimklUpstreamException
import vault.medialibrary.simkl.authorization.SimklOAuthClient
import vault.medialibrary.simkl.authorization.SimklTokenResponse
import vault.medialibrary.watchlist.WatchlistProperties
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
    private val settings = WatchlistProperties()

    private val connections = mockk<LinkedAccountRepository>()
    private val codec = mockk<EncryptedJson>()
    private val oauth = mockk<SimklOAuthClient>()
    private val service = SimklConnectionService(connections, codec, oauth, settings, clock)

    private fun connectionRecord(bytes: ByteArray = byteArrayOf(1, 2, 3)): LinkedAccount = LinkedAccount(
        id = connectionId,
        userId = this@SimklConnectionServiceTests.userId,
        provider = ServiceProvider.simkl,
        externalAccountId = "9343479",
        credentials = bytes,
        authorizationGeneration = generation,
        reauthorizationRequired = false,
    )

    @Test
    fun `unreadable credentials require reconnect before contacting Simkl`() {
        val row = connectionRecord()
        val context = EncryptionContext("simkl:account:$userId:${row.externalAccountId}")
        every { oauth.isConfigured() } returns true
        every { connections.findSingleAccount(userId, ServiceProvider.simkl) } returns row
        every { codec.decrypt<SimklStoredToken>(row.credentials, context) } throws UnreadablePayloadException()
        justRun { connections.markReauthorizationRequired(row) }

        assertThat(service.getValidConnection(userId)).isNull()

        verify(exactly = 1) { connections.markReauthorizationRequired(row) }
        verify(exactly = 0) { oauth.refreshToken(any()) }
    }

    @Test
    fun `getValidConnection returns fresh token without refreshing`() {
        val row = connectionRecord()
        every { oauth.isConfigured() } returns true
        every { connections.findSingleAccount(userId, ServiceProvider.simkl) } returns row
        every { codec.decrypt<SimklStoredToken>(row.credentials, any()) } returns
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
        every { connections.findSingleAccount(userId, ServiceProvider.simkl) } returns row
        every { codec.decrypt<SimklStoredToken>(row.credentials, any()) } returns
            SimklStoredToken("expired", "bad-refresh", "media:read", now.minusSeconds(60), "Dost")
        val claim = row.copy(refreshLeaseId = UUID.randomUUID())
        every { connections.claimRefresh(row) } returns claim
        every { oauth.refreshToken("bad-refresh") } throws SimklOAuthRejectedException("invalid_grant")
        justRun { connections.markReauthorizationRequired(claim, claim.refreshLeaseId) }
        justRun { connections.releaseRefresh(claim) }

        val active = service.getValidConnection(userId)

        assertThat(active).isNull()
        verify(exactly = 1) { connections.markReauthorizationRequired(claim, claim.refreshLeaseId) }
        verify(exactly = 1) { connections.releaseRefresh(claim) }
    }

    @Test
    fun `transient refresh failure rethrows and releases lease without revoking connection`() {
        val row = connectionRecord()
        every { oauth.isConfigured() } returns true
        every { connections.findSingleAccount(userId, ServiceProvider.simkl) } returns row
        every { codec.decrypt<SimklStoredToken>(row.credentials, any()) } returns
            SimklStoredToken("expired", "refresh-1", "media:read", now.minusSeconds(60), "Dost")
        every { connections.claimRefresh(row) } returns row
        every { oauth.refreshToken("refresh-1") } throws SimklUpstreamException("timeout")
        justRun { connections.releaseRefresh(row) }

        assertThrows<SimklUpstreamException> {
            service.getValidConnection(userId)
        }
        verify(exactly = 1) { connections.releaseRefresh(row) }
        verify(exactly = 0) { connections.markReauthorizationRequired(any(), any()) }
    }

    @Test
    fun `lost refresh lease without rotation throws ConnectionBusyException`() {
        val row = connectionRecord()
        every { oauth.isConfigured() } returns true
        every { connections.findSingleAccount(userId, ServiceProvider.simkl) } returns row
        every { codec.decrypt<SimklStoredToken>(row.credentials, any()) } returns
            SimklStoredToken("expired", "refresh-1", "media:read", now.minusSeconds(60), "Dost")
        every { connections.claimRefresh(row) } returns null
        every { connections.findOwned(userId, connectionId) } returns row

        assertThrows<ConnectionBusyException> {
            service.getValidConnection(userId)
        }
    }

    @Test
    fun `successful refresh rotates ciphertext and saves refreshed credentials`() {
        val row = connectionRecord()
        val rotatedBytes = byteArrayOf(9, 8, 7)
        every { oauth.isConfigured() } returns true
        every { connections.findSingleAccount(userId, ServiceProvider.simkl) } returns row
        every { codec.decrypt<SimklStoredToken>(row.credentials, any()) } returns
            SimklStoredToken("expired", "refresh-1", "media:read", now.minusSeconds(60), "Dost")
        every { connections.claimRefresh(row) } returns row
        every { oauth.refreshToken("refresh-1") } returns
            SimklTokenResponse("access-2", "refresh-2", 604_800L, "media:read")
        every { codec.encrypt(any<SimklStoredToken>(), any()) } returns rotatedBytes
        justRun { connections.saveRefreshed(row, rotatedBytes) }

        val active = service.getValidConnection(userId)

        assertThat(active).isNotNull
        assertThat(active!!.credentials.accessToken).isEqualTo("access-2")
        verify(exactly = 1) { connections.saveRefreshed(row, rotatedBytes) }
    }

    @Test
    fun `late unauthorized response reuses the token refreshed by another worker`() {
        val row = connectionRecord()
        every { oauth.isConfigured() } returns true
        every { connections.findSingleAccount(userId, ServiceProvider.simkl) } returns row
        every { codec.decrypt<SimklStoredToken>(row.credentials, any()) } returnsMany
            listOf("older", "newer").map { SimklStoredToken(it, "refresh", "media:read", now.plusSeconds(172800)) }
        val rejected = requireNotNull(service.getValidConnection(userId))
        assertThat(service.getValidConnection(userId, rejected)?.credentials?.accessToken).isEqualTo("newer")
        verify(exactly = 0) { connections.claimRefresh(any()) }
    }
}
