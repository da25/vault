package vault.medialibrary.connection

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import vault.medialibrary.credentials.CredentialCodec
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.jooq.tables.records.ServiceConnectionRecord
import vault.medialibrary.provider.realdebrid.DeviceCredentials
import vault.medialibrary.provider.realdebrid.RealDebridClient
import vault.medialibrary.provider.realdebrid.RealDebridCredentials
import vault.medialibrary.provider.realdebrid.RealDebridTokens
import java.time.Instant
import java.util.UUID
import kotlin.test.assertFailsWith

internal class RealDebridAccessTests {
    private val connections = mockk<ConnectionRepository>()
    private val codec = mockk<CredentialCodec>()
    private val provider = mockk<RealDebridClient>()
    private val access = RealDebridAccess(connections, codec, provider)
    private val original =
        ServiceConnectionRecord().apply {
            id = UUID.randomUUID()
            userId = UUID.randomUUID()
            authorizationGeneration = UUID.randomUUID()
            this.provider = ServiceProvider.real_debrid
            credentials = byteArrayOf(1)
        }
    private val expired = credentials("old", Instant.EPOCH)

    @Test
    fun `a refresh loser reuses the winners token without another upstream refresh`() {
        val winner = original.copy().apply { credentials = byteArrayOf(2) }
        every { connections.findOwned(original.userId!!, original.id!!) } returnsMany listOf(original, winner)
        every { codec.decode(original.credentials!!, RealDebridCredentials::class.java) } returns expired
        every { connections.claimRefresh(original) } returns null
        every { codec.decode(winner.credentials!!, RealDebridCredentials::class.java) } returns
            credentials("rotated", Instant.now().plusSeconds(600))
        val token = access.authorized(original.userId!!, original.id!!, original.authorizationGeneration) { it }
        assertThat(token).isEqualTo("rotated")
        verify(exactly = 0) { provider.refresh(any(), any()) }
        verify(exactly = 0) { connections.releaseRefresh(any()) }
    }

    @Test
    fun `a refresh loser never reuses a new authorization`() {
        val reauthorized =
            original.copy().apply {
                authorizationGeneration = UUID.randomUUID()
                credentials = byteArrayOf(2)
            }
        every { connections.findOwned(original.userId!!, original.id!!) } returnsMany listOf(original, reauthorized)
        every { codec.decode(original.credentials!!, RealDebridCredentials::class.java) } returns expired
        every { connections.claimRefresh(original) } returns null
        assertFailsWith<ConnectionReauthorizationRequired> {
            access.authorized(original.userId!!, original.id!!, original.authorizationGeneration) { it }
        }
        verify(exactly = 0) { provider.refresh(any(), any()) }
    }

    @Test
    fun `refresh cleanup cannot mask the original failure`() {
        val failure = IllegalStateException("synthetic refresh failure")
        val cleanup = IllegalStateException("synthetic release failure")
        every { connections.findOwned(original.userId!!, original.id!!) } returns original
        every { codec.decode(original.credentials!!, RealDebridCredentials::class.java) } returns expired
        every { connections.claimRefresh(original) } returns original
        every { provider.refresh(expired.client, expired.tokens.refreshToken) } throws failure
        every { connections.releaseRefresh(original) } throws cleanup
        val caught =
            assertFailsWith<IllegalStateException> {
                access.authorized(original.userId!!, original.id!!) { it }
            }
        assertThat(caught).isSameAs(failure)
        assertThat(caught.suppressed).containsExactly(cleanup)
    }

    private fun credentials(token: String, expiry: Instant) = RealDebridCredentials(
        DeviceCredentials("synthetic", "synthetic"),
        RealDebridTokens(token, "synthetic-refresh", 600, "Bearer"),
        expiry,
    )
}
