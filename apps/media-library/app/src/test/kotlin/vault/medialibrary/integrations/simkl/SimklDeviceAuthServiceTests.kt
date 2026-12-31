package vault.medialibrary.integrations.simkl

import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import io.mockk.slot
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.transaction.TransactionStatus
import org.springframework.transaction.support.TransactionCallback
import org.springframework.transaction.support.TransactionTemplate
import vault.medialibrary.connection.ConnectionBusyException
import vault.medialibrary.connection.LinkedAccountRepository
import vault.medialibrary.connection.ProviderNotConfiguredException
import vault.medialibrary.connection.authorization.AccountAuthorizationRepository
import vault.medialibrary.connection.authorization.AuthorizationAttempt
import vault.medialibrary.connection.authorization.ConnectionAuthorization
import vault.medialibrary.crypto.EncryptedJson
import vault.medialibrary.crypto.EncryptionContext
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.simkl.SimklProperties
import vault.medialibrary.simkl.account.SimklAccountClient
import vault.medialibrary.simkl.account.SimklUserProfile
import vault.medialibrary.simkl.authorization.SimklDeviceCodeResponse
import vault.medialibrary.simkl.authorization.SimklDevicePollResult
import vault.medialibrary.simkl.authorization.SimklOAuthClient
import vault.medialibrary.simkl.authorization.SimklTokenResponse
import java.time.Instant
import java.util.UUID

internal class SimklDeviceAuthServiceTests {
    private val now = Instant.parse("2026-12-25T10:00:00Z")
    private val userId = UUID.randomUUID()
    private val attemptId = UUID.randomUUID()
    private val leaseId = UUID.randomUUID()

    private val authorizations = mockk<AccountAuthorizationRepository>()
    private val codec = mockk<EncryptedJson>()
    private val oauth = mockk<SimklOAuthClient>()
    private val client = mockk<SimklAccountClient>()
    private val simklConnections = mockk<SimklConnectionService>()
    private val connections = mockk<LinkedAccountRepository>()
    private val transactions =
        mockk<TransactionTemplate>().apply {
            every { execute(any<TransactionCallback<UUID>>()) } answers {
                firstArg<TransactionCallback<UUID>>().doInTransaction(mockk<TransactionStatus>(relaxed = true))
            }
        }

    private val service =
        SimklDeviceAuthService(
            authorizations,
            codec,
            oauth,
            client,
            simklConnections,
            connections,
            transactions,
            mockk(relaxed = true),
            SimklProperties(),
        )

    private fun pendingRow(accountId: UUID? = null, pollIntervalSeconds: Int = 5): AuthorizationAttempt =
        AuthorizationAttempt(
            id = attemptId,
            userId = userId,
            state = if (accountId == null) {
                byteArrayOf(1, 2, 3)
            } else {
                null
            },
            expiresAt = now.plusSeconds(600),
            pollIntervalSeconds = pollIntervalSeconds,
            leaseId = if (accountId == null) {
                leaseId
            } else {
                null
            },
            accountId = accountId,
        )

    @Test
    fun `start throws 503 when Simkl is not configured`() {
        every { oauth.isConfigured() } returns false
        assertThatThrownBy { service.start(userId) }.isInstanceOf(ProviderNotConfiguredException::class.java)
    }

    @Test
    fun `start requests device code, encrypts state, and returns pending authorization`() {
        every { oauth.isConfigured() } returns true
        every { oauth.requestDeviceCode() } returns
            SimklDeviceCodeResponse("dev-secret", "ABCD-1234", "https://simkl.com/pin?user_code=ABCD-1234", 600L, 5)
        val createdId = slot<UUID>()
        every { codec.encrypt(any<SimklDeviceSessionState>(), any()) } returns byteArrayOf(9, 8, 7)
        every {
            authorizations.create(ServiceProvider.simkl, userId, any(), capture(createdId), 600L, 5)
        } returns pendingRow()

        val auth = service.start(userId)
        val context = EncryptionContext("simkl:approval:$userId:${createdId.captured}")
        verify { codec.encrypt(any<SimklDeviceSessionState>(), context) }
        assertThat(auth.provider).isEqualTo(ServiceProvider.simkl)
        assertThat(auth.flow.userCode).isEqualTo("ABCD-1234")
        assertThat(auth.flow.pollIntervalSeconds).isEqualTo(5)
    }

    @Test
    fun `complete returns idempotent completed receipt and respects a declined database claim`() {
        every { authorizations.claim(ServiceProvider.simkl, userId, attemptId, any()) } returns null
        val savedConnId = UUID.randomUUID()
        every { authorizations.find(ServiceProvider.simkl, userId, attemptId) } returns
            pendingRow(accountId = savedConnId)
        val completed = service.complete(userId, attemptId) as ConnectionAuthorization.Completed
        assertThat(completed.connectionId).isEqualTo(savedConnId)

        val throttledRow = pendingRow()
        every { authorizations.find(ServiceProvider.simkl, userId, attemptId) } returns throttledRow
        every { codec.decrypt<SimklDeviceSessionState>(any(), any()) } returns
            SimklDeviceSessionState("dev", "CODE-1", "https://simkl.com/pin")
        val pending = service.complete(userId, attemptId) as ConnectionAuthorization.Pending
        assertThat(pending.flow.userCode).isEqualTo("CODE-1")
        verify(exactly = 0) { oauth.pollDeviceToken(any()) }
    }

    @Test
    fun `complete handles Pending, SlowDown, Expired, Denied, and Approved transitions`() {
        val row = pendingRow()
        val state = SimklDeviceSessionState("dev-code", "CODE-1", "https://simkl.com/pin")
        every { codec.decrypt<SimklDeviceSessionState>(any(), any()) } returns state
        every { authorizations.find(ServiceProvider.simkl, userId, attemptId) } returns row
        every { authorizations.claim(ServiceProvider.simkl, userId, attemptId, any()) } returns row
        every { authorizations.release(attemptId, leaseId) } just runs
        every { authorizations.updateNextPoll(attemptId, leaseId, any()) } just runs
        every { authorizations.terminatePoll(attemptId, leaseId) } returns true

        every { oauth.isConfigured() } returns false
        assertThatThrownBy {
            service.complete(
                userId,
                attemptId,
            )
        }.isInstanceOf(ProviderNotConfiguredException::class.java)
        verify(exactly = 0) { oauth.pollDeviceToken(any()) }
        verify { authorizations.release(attemptId, leaseId) }
        every { oauth.isConfigured() } returns true

        // Pending
        every { oauth.pollDeviceToken("dev-code") } returns SimklDevicePollResult.Pending
        val p1 = service.complete(userId, attemptId) as ConnectionAuthorization.Pending
        assertThat(p1.flow.pollIntervalSeconds).isEqualTo(5)

        // SlowDown bumps interval by +5s
        every { oauth.pollDeviceToken("dev-code") } returns SimklDevicePollResult.SlowDown
        val p2 = service.complete(userId, attemptId) as ConnectionAuthorization.Pending
        assertThat(p2.flow.pollIntervalSeconds).isEqualTo(10)

        // Expired deletes row and throws 410
        every { oauth.pollDeviceToken("dev-code") } returns SimklDevicePollResult.Expired
        assertThatThrownBy { service.complete(userId, attemptId) }
            .isInstanceOf(SimklDeviceSessionExpiredException::class.java)

        // Denied deletes row and throws 403
        every { oauth.pollDeviceToken("dev-code") } returns SimklDevicePollResult.Denied
        assertThatThrownBy { service.complete(userId, attemptId) }
            .isInstanceOf(SimklAuthorizationDeniedException::class.java)

        every { authorizations.terminatePoll(attemptId, leaseId) } returns false
        assertThatThrownBy { service.complete(userId, attemptId) }
            .isInstanceOf(ConnectionBusyException::class.java)
        verify(exactly = 0) { authorizations.cancel(any(), any(), any()) }

        // Approved saves connection atomically and returns Completed
        val tokens = SimklTokenResponse("acc-1", "ref-1", 3600L, "media:read")
        val profile = SimklUserProfile("9343479", "Dost")
        val savedId = UUID.randomUUID()
        every { oauth.pollDeviceToken("dev-code") } returns SimklDevicePollResult.Approved(tokens)
        every { client.fetchUserProfile("acc-1") } returns profile
        every { simklConnections.saveConnection(userId, profile, tokens) } returns savedId
        every { authorizations.complete(attemptId, leaseId, savedId) } returns true
        val done = service.complete(userId, attemptId) as ConnectionAuthorization.Completed
        assertThat(done.connectionId).isEqualTo(savedId)

        // Lost lease on complete throws ConnectionBusyException so transaction rolls back cleanly
        every { authorizations.complete(attemptId, leaseId, savedId) } returns false
        assertThatThrownBy { service.complete(userId, attemptId) }
            .isInstanceOf(ConnectionBusyException::class.java)
    }

    @Test
    fun `cancel delegates to repository`() {
        every { authorizations.cancel(ServiceProvider.simkl, userId, attemptId) } returns true
        assertThat(service.cancel(userId, attemptId)).isTrue()
    }
}
