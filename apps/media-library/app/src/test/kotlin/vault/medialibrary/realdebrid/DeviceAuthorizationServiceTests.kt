package vault.medialibrary.realdebrid

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.transaction.TransactionStatus
import org.springframework.transaction.support.TransactionCallback
import org.springframework.transaction.support.TransactionTemplate
import vault.medialibrary.connection.LinkedAccountRepository
import vault.medialibrary.connection.authorization.ConnectionAuthorization
import vault.medialibrary.connection.authorization.DeviceCodeFlow
import vault.medialibrary.crypto.EncryptedJson
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.realdebrid.authorization.ClaimedDeviceAuthorizationAttempt
import vault.medialibrary.realdebrid.authorization.DeviceAuthorizationAttempt
import vault.medialibrary.realdebrid.authorization.DeviceAuthorizationRepository
import vault.medialibrary.realdebrid.authorization.DeviceAuthorizationService
import vault.medialibrary.realdebrid.authorization.DeviceAuthorizationState.Authorized
import vault.medialibrary.realdebrid.authorization.DeviceAuthorizationState.AwaitingApproval
import vault.medialibrary.realdebrid.authorization.DeviceAuthorizationStateCodec
import vault.medialibrary.realdebrid.client.DeviceCode
import vault.medialibrary.realdebrid.client.DeviceCredentials
import vault.medialibrary.realdebrid.client.RealDebridClient
import vault.medialibrary.realdebrid.client.RealDebridOAuthClient
import vault.medialibrary.realdebrid.client.RealDebridTokens
import vault.medialibrary.realdebrid.client.RealDebridUser
import java.net.URI
import java.time.Clock
import java.time.Instant
import java.util.UUID
import kotlin.test.assertFailsWith

internal class DeviceAuthorizationServiceTests {
    private val oauth = mockk<RealDebridOAuthClient>()
    private val provider = mockk<RealDebridClient>()
    private val attempts = mockk<DeviceAuthorizationRepository>()
    private val states = mockk<DeviceAuthorizationStateCodec>()
    private val credentials = mockk<EncryptedJson>()
    private val connections = mockk<LinkedAccountRepository>()
    private val transactions =
        object : TransactionTemplate() {
            override fun <T> execute(action: TransactionCallback<T>): T =
                action.doInTransaction(mockk<TransactionStatus>(relaxed = true))
        }
    private val service =
        DeviceAuthorizationService(
            oauth,
            provider,
            attempts,
            states,
            credentials,
            connections,
            transactions,
            clock = Clock.systemUTC(),
        )
    private val userId = UUID.randomUUID()
    private val device = DeviceCode("synthetic-device", "TEST", URI("https://real-debrid.com/device"), 300, 1)
    private val attemptId = UUID.randomUUID()
    private val attemptState = byteArrayOf(1)
    private val expiresAt = Instant.now().plusSeconds(300)
    private val pending =
        DeviceAuthorizationAttempt.Pending(
            id = attemptId,
            userId = userId,
            state = attemptState,
            expiresAt = expiresAt,
            interval = 1,
        )
    private val attempt =
        ClaimedDeviceAuthorizationAttempt(
            id = attemptId,
            userId = userId,
            state = attemptState,
            expiresAt = expiresAt,
            interval = 1,
            leaseId = UUID.randomUUID(),
        )
    private val authorized =
        Authorized(
            device,
            DeviceCredentials("synthetic-client", "synthetic-secret"),
            RealDebridTokens("synthetic-access", "synthetic-refresh", 3600, "Bearer"),
            Instant.now().plusSeconds(3600),
        )

    init {
        every { attempts.find(attempt.id, userId) } returns pending
        every { attempts.claim(attempt.id, userId) } returns attempt
        every { states.decode(attempt.state, userId, attempt.id) } returns authorized
    }

    @Test
    fun `committed authorization needs no further lease cleanup`() {
        val account = RealDebridUser(42, "synthetic", "synthetic@example.invalid")
        val connectionId = UUID.randomUUID()
        val encoded = byteArrayOf(9, 9)
        every { provider.user(authorized.tokens.accessToken) } returns account
        every { credentials.encrypt(any(), any()) } returns encoded
        every {
            connections.linkInventoryAccount(ServiceProvider.real_debrid, userId, account.id.toString(), encoded)
        } returns connectionId
        every { attempts.complete(attempt, connectionId) } returns Unit

        val expected =
            ConnectionAuthorization.Completed(
                id = attempt.id,
                provider = ServiceProvider.real_debrid,
                connectionId = connectionId,
                expiresAt = expiresAt,
            )
        assertThat(service.complete(userId, attempt.id)).isEqualTo(expected)
        verify(exactly = 0) { attempts.release(any()) }
    }

    @Test
    fun `cleanup failure cannot mask the original authorization failure`() {
        val failure = IllegalStateException("synthetic provider failure")
        val cleanup = IllegalStateException("synthetic release failure")
        every { provider.user(authorized.tokens.accessToken) } throws failure
        every { attempts.release(attempt) } throws cleanup

        val caught = assertFailsWith<IllegalStateException> { service.complete(userId, attempt.id) }

        assertThat(caught).isSameAs(failure)
        assertThat(caught.suppressed).containsExactly(cleanup)
        verify(exactly = 1) { attempts.release(attempt) }
    }

    @Test
    fun `pending approval releases its lease and preserves the polling interval`() {
        every { states.decode(attempt.state, userId, attempt.id) } returns AwaitingApproval(device)
        every { oauth.credentials(device.deviceCode) } returns null
        every { attempts.release(attempt) } returns Unit

        val expectedPending =
            ConnectionAuthorization.Pending(
                id = attempt.id,
                provider = ServiceProvider.real_debrid,
                expiresAt = expiresAt,
                flow =
                DeviceCodeFlow(
                    userCode = device.userCode,
                    verificationUrl = device.verificationUrl,
                    pollIntervalSeconds = attempt.interval,
                ),
            )
        assertThat(service.complete(userId, attempt.id)).isEqualTo(expectedPending)
        verify(exactly = 1) { attempts.release(attempt) }
        verify(exactly = 0) { attempts.complete(any(), any()) }
    }

    @Test
    fun `failed pending release is reported without retrying cleanup`() {
        val failure = IllegalStateException("synthetic release failure")
        every { states.decode(attempt.state, userId, attempt.id) } returns AwaitingApproval(device)
        every { oauth.credentials(device.deviceCode) } returns null
        every { attempts.release(attempt) } throws failure

        assertThat(assertFailsWith<IllegalStateException> { service.complete(userId, attempt.id) }).isSameAs(failure)
        verify(exactly = 1) { attempts.release(attempt) }
        verify(exactly = 0) { attempts.complete(any(), any()) }
    }
}
