package vault.medialibrary.realdebrid

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import vault.medialibrary.connection.ConnectionReauthorizationRequiredException
import vault.medialibrary.connection.LinkedAccount
import vault.medialibrary.connection.LinkedAccountRepository
import vault.medialibrary.crypto.EncryptedJson
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.realdebrid.client.DeviceCredentials
import vault.medialibrary.realdebrid.client.RealDebridOAuthClient
import vault.medialibrary.realdebrid.client.RealDebridTokens
import java.time.Clock
import java.time.Instant
import java.util.UUID
import kotlin.test.assertFailsWith

internal class RealDebridAccessTests {
    private val connections = mockk<LinkedAccountRepository>()
    private val codec = mockk<EncryptedJson>()
    private val provider = mockk<RealDebridOAuthClient>()
    private val access = RealDebridAccess(connections, codec, provider, clock = Clock.systemUTC())
    private val original =
        LinkedAccount(
            id = UUID.randomUUID(),
            userId = UUID.randomUUID(),
            externalAccountId = "42",
            authorizationGeneration = UUID.randomUUID(),
            provider = ServiceProvider.real_debrid,
            credentials = byteArrayOf(1),
        )
    private val expired = credentials("old", Instant.EPOCH)

    @Test
    fun `an account requiring reauthorization cannot use its stored credentials`() {
        assertFailsWith<ConnectionReauthorizationRequiredException> {
            access.authorized(original.copy(reauthorizationRequired = true)) { error("Unexpected provider call") }
        }
        verify(exactly = 0) { connections.claimRefresh(any()) }
    }

    @Test
    fun `a refresh loser respects a concurrent rejection`() {
        every { codec.decrypt<RealDebridCredentials>(original.credentials, any()) } returns expired
        every { connections.claimRefresh(original) } returns null
        every { connections.findOwned(original.userId, original.id) } returns
            original.copy(reauthorizationRequired = true)
        assertFailsWith<ConnectionReauthorizationRequiredException> {
            access.authorized(original) { it }
        }
    }

    @Test
    fun `a refresh loser reuses the winners token without another upstream refresh`() {
        val winner = original.copy(credentials = byteArrayOf(2))
        every { connections.findOwned(original.userId, original.id) } returns winner
        every { codec.decrypt<RealDebridCredentials>(original.credentials, any()) } returns expired
        every { connections.claimRefresh(original) } returns null
        every { codec.decrypt<RealDebridCredentials>(winner.credentials, any()) } returns
            credentials("rotated", Instant.now().plusSeconds(600))
        val token = access.authorized(original) { it }
        assertThat(token).isEqualTo("rotated")
        verify(exactly = 0) { provider.refresh(any(), any()) }
        verify(exactly = 0) { connections.releaseRefresh(any()) }
    }

    @Test
    fun `a refresh loser never reuses a new authorization`() {
        val reauthorized =
            original.copy(authorizationGeneration = UUID.randomUUID(), credentials = byteArrayOf(2))
        every { connections.findOwned(original.userId, original.id) } returns reauthorized
        every { codec.decrypt<RealDebridCredentials>(original.credentials, any()) } returns expired
        every { connections.claimRefresh(original) } returns null
        assertFailsWith<ConnectionReauthorizationRequiredException> {
            access.authorized(original) { it }
        }
        verify(exactly = 0) { provider.refresh(any(), any()) }
    }

    @Test
    fun `refresh cleanup cannot mask the original failure`() {
        val failure = IllegalStateException("synthetic refresh failure")
        val cleanup = IllegalStateException("synthetic release failure")
        every { codec.decrypt<RealDebridCredentials>(original.credentials, any()) } returns expired
        every { connections.claimRefresh(original) } returns original
        every { provider.refresh(expired.client, expired.tokens.refreshToken) } throws failure
        every { connections.releaseRefresh(original) } throws cleanup
        val caught =
            assertFailsWith<IllegalStateException> {
                access.authorized(original) { it }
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
