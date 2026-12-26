package vault.medialibrary.watchlist.simkl

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.jooq.DSLContext
import org.jooq.DeleteConditionStep
import org.jooq.DeleteUsingStep
import org.jooq.InsertSetMoreStep
import org.jooq.InsertSetStep
import org.jooq.SelectConditionStep
import org.jooq.SelectWhereStep
import org.jooq.UpdateConditionStep
import org.jooq.UpdateResultStep
import org.jooq.UpdateSetFirstStep
import org.jooq.UpdateSetMoreStep
import org.junit.jupiter.api.Test
import org.springframework.transaction.TransactionStatus
import org.springframework.transaction.support.TransactionCallback
import org.springframework.transaction.support.TransactionTemplate
import vault.medialibrary.CredentialCodec
import vault.medialibrary.connection.Connection
import vault.medialibrary.connection.ConnectionAuthorization
import vault.medialibrary.connection.ConnectionNotFound
import vault.medialibrary.connection.ConnectionRepository
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.jooq.tables.records.SimklDeviceAuthorizationRecord
import vault.medialibrary.jooq.tables.references.SIMKL_DEVICE_AUTHORIZATION
import vault.medialibrary.simkl.SimklClient
import vault.medialibrary.simkl.SimklDeviceCodeResponse
import vault.medialibrary.simkl.SimklDevicePollResult
import vault.medialibrary.simkl.SimklOAuthClient
import vault.medialibrary.simkl.SimklTokenResponse
import vault.medialibrary.simkl.SimklUserProfile
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

internal class SimklDeviceAuthServiceTests {
    private val now = Instant.parse("2026-12-25T10:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val userId = UUID.randomUUID()
    private val attemptId = UUID.randomUUID()
    private val leaseId = UUID.randomUUID()

    private val dsl = mockk<DSLContext>(relaxed = true)
    private val codec = mockk<CredentialCodec>()
    private val oauth = mockk<SimklOAuthClient>()
    private val client = mockk<SimklClient>()
    private val simklConnections = mockk<SimklConnectionService>()
    private val connections = mockk<ConnectionRepository>()
    private val transactions =
        mockk<TransactionTemplate>().apply {
            every { execute(any<TransactionCallback<UUID>>()) } answers {
                firstArg<TransactionCallback<UUID>>().doInTransaction(mockk<TransactionStatus>(relaxed = true))
            }
        }

    private val service =
        SimklDeviceAuthService(dsl, codec, oauth, client, simklConnections, connections, transactions, clock)

    private fun pendingRow(
        nextPollAt: Instant = now.minusSeconds(1),
        connectionId: UUID? = null,
        intervalSeconds: Int = 5,
    ): SimklDeviceAuthorizationRecord = SimklDeviceAuthorizationRecord(
        id = attemptId,
        userId = userId,
        state = byteArrayOf(1, 2, 3),
        intervalSeconds = intervalSeconds,
        expiresAt = now.plusSeconds(600).atOffset(ZoneOffset.UTC),
        nextPollAt = nextPollAt.atOffset(ZoneOffset.UTC),
        leaseId = leaseId,
        leaseUntil = now.plusSeconds(30).atOffset(ZoneOffset.UTC),
        connectionId = connectionId,
    )

    private fun stubSelectRow(row: SimklDeviceAuthorizationRecord?) {
        val whereStep = mockk<SelectWhereStep<SimklDeviceAuthorizationRecord>>()
        val condStep = mockk<SelectConditionStep<SimklDeviceAuthorizationRecord>>()
        every { dsl.selectFrom(SIMKL_DEVICE_AUTHORIZATION) } returns whereStep
        every { whereStep.where(any<org.jooq.Condition>()) } returns condStep
        every { condStep.fetchOne() } returns row
    }

    private fun stubClaim(claimed: SimklDeviceAuthorizationRecord?) {
        val firstStep = mockk<UpdateSetFirstStep<SimklDeviceAuthorizationRecord>>(relaxed = true)
        val moreStep = mockk<UpdateSetMoreStep<SimklDeviceAuthorizationRecord>>(relaxed = true)
        val condStep = mockk<UpdateConditionStep<SimklDeviceAuthorizationRecord>>(relaxed = true)
        val resultStep = mockk<UpdateResultStep<SimklDeviceAuthorizationRecord>>(relaxed = true)
        every { dsl.update(SIMKL_DEVICE_AUTHORIZATION) } returns firstStep
        every { firstStep.set(SIMKL_DEVICE_AUTHORIZATION.LEASE_ID, any<UUID>()) } returns moreStep
        every { moreStep.set(SIMKL_DEVICE_AUTHORIZATION.LEASE_UNTIL, any<java.time.OffsetDateTime>()) } returns moreStep
        every { moreStep.where(any<org.jooq.Condition>()) } returns condStep
        every { condStep.returning() } returns resultStep
        every { resultStep.fetchOne() } returns claimed

        // Also allow updateNextPoll / releaseLease / completion update chains
        every { firstStep.set(SIMKL_DEVICE_AUTHORIZATION.INTERVAL_SECONDS, any<Int>()) } returns moreStep
        every { firstStep.set(SIMKL_DEVICE_AUTHORIZATION.CONNECTION_ID, any<UUID>()) } returns moreStep
        every { firstStep.setNull(SIMKL_DEVICE_AUTHORIZATION.LEASE_ID) } returns moreStep
        every { moreStep.set(SIMKL_DEVICE_AUTHORIZATION.NEXT_POLL_AT, any<java.time.OffsetDateTime>()) } returns
            moreStep
        every { moreStep.setNull(SIMKL_DEVICE_AUTHORIZATION.LEASE_ID) } returns moreStep
        every { moreStep.setNull(SIMKL_DEVICE_AUTHORIZATION.LEASE_UNTIL) } returns moreStep
        every { condStep.execute() } returns 1
    }

    private fun stubDelete(rows: Int = 1) {
        val deleteStep = mockk<DeleteUsingStep<SimklDeviceAuthorizationRecord>>()
        val condStep = mockk<DeleteConditionStep<SimklDeviceAuthorizationRecord>>()
        every { dsl.deleteFrom(SIMKL_DEVICE_AUTHORIZATION) } returns deleteStep
        every { deleteStep.where(any<org.jooq.Condition>()) } returns condStep
        every { condStep.execute() } returns rows
    }

    @Test
    fun `start throws 503 when Simkl is not configured and 404 when reconnecting non-Simkl connection`() {
        every { oauth.isConfigured() } returns false
        assertThatThrownBy { service.start(userId) }.isInstanceOf(SimklNotConfiguredException::class.java)

        every { oauth.isConfigured() } returns true
        val rdConnId = UUID.randomUUID()
        every { connections.summary(userId, rdConnId) } returns
            Connection(id = rdConnId, externalAccountId = "42", provider = ServiceProvider.real_debrid)
        assertThatThrownBy { service.start(userId, rdConnId) }.isInstanceOf(ConnectionNotFound::class.java)
    }

    @Test
    fun `start requests device code, encrypts state, and returns pending authorization`() {
        every { oauth.isConfigured() } returns true
        every { oauth.requestDeviceCode() } returns
            SimklDeviceCodeResponse("dev-secret", "ABCD-1234", "https://simkl.com/pin?user_code=ABCD-1234", 600L, 5)
        every { codec.encode(any<SimklDeviceSessionState>(), any()) } returns byteArrayOf(9, 8, 7)

        val insertStep = mockk<InsertSetStep<SimklDeviceAuthorizationRecord>>(relaxed = true)
        val moreStep = mockk<InsertSetMoreStep<SimklDeviceAuthorizationRecord>>(relaxed = true)
        every { dsl.insertInto(SIMKL_DEVICE_AUTHORIZATION) } returns insertStep
        every { insertStep.set(SIMKL_DEVICE_AUTHORIZATION.ID, any<UUID>()) } returns moreStep
        every { moreStep.execute() } returns 1

        val auth = service.start(userId) as ConnectionAuthorization.Pending
        assertThat(auth.provider).isEqualTo(ServiceProvider.simkl)
        assertThat(auth.flow.userCode).isEqualTo("ABCD-1234")
        assertThat(auth.flow.pollIntervalSeconds).isEqualTo(5)
    }

    @Test
    fun `complete returns idempotent completed receipt and throttles before nextPollAt`() {
        val savedConnId = UUID.randomUUID()
        stubSelectRow(pendingRow(connectionId = savedConnId))
        val completed = service.complete(userId, attemptId) as ConnectionAuthorization.Completed
        assertThat(completed.connectionId).isEqualTo(savedConnId)

        val throttledRow = pendingRow(nextPollAt = now.plusSeconds(4))
        stubSelectRow(throttledRow)
        every { codec.decode(any(), SimklDeviceSessionState::class.java, any()) } returns
            SimklDeviceSessionState("dev", "CODE-1", "https://simkl.com/pin")
        val pending = service.complete(userId, attemptId) as ConnectionAuthorization.Pending
        assertThat(pending.flow.userCode).isEqualTo("CODE-1")
        verify(exactly = 0) { oauth.pollDeviceToken(any()) }
    }

    @Test
    fun `complete handles Pending, SlowDown, Expired, Denied, and Approved transitions`() {
        val row = pendingRow()
        val state = SimklDeviceSessionState("dev-code", "CODE-1", "https://simkl.com/pin")
        every { codec.decode(any(), SimklDeviceSessionState::class.java, any()) } returns state

        // Pending
        stubSelectRow(row)
        stubClaim(row)
        every { oauth.pollDeviceToken("dev-code") } returns SimklDevicePollResult.Pending
        val p1 = service.complete(userId, attemptId) as ConnectionAuthorization.Pending
        assertThat(p1.flow.pollIntervalSeconds).isEqualTo(5)

        // SlowDown bumps interval by +5s
        stubSelectRow(row)
        stubClaim(row)
        every { oauth.pollDeviceToken("dev-code") } returns SimklDevicePollResult.SlowDown
        val p2 = service.complete(userId, attemptId) as ConnectionAuthorization.Pending
        assertThat(p2.flow.pollIntervalSeconds).isEqualTo(10)

        // Expired deletes row and throws 410
        stubSelectRow(row)
        stubClaim(row)
        stubDelete(1)
        every { oauth.pollDeviceToken("dev-code") } returns SimklDevicePollResult.Expired
        assertThatThrownBy { service.complete(userId, attemptId) }
            .isInstanceOf(SimklDeviceSessionExpiredException::class.java)

        // Denied deletes row and throws 403
        stubSelectRow(row)
        stubClaim(row)
        stubDelete(1)
        every { oauth.pollDeviceToken("dev-code") } returns SimklDevicePollResult.Denied
        assertThatThrownBy { service.complete(userId, attemptId) }
            .isInstanceOf(SimklAuthorizationDeniedException::class.java)

        // Approved saves connection atomically and returns Completed
        stubSelectRow(row)
        stubClaim(row)
        val tokens = SimklTokenResponse("acc-1", "ref-1", 3600L, "media:read")
        val profile = SimklUserProfile("9343479", "Dost")
        val savedId = UUID.randomUUID()
        every { oauth.pollDeviceToken("dev-code") } returns SimklDevicePollResult.Approved(tokens)
        every { client.fetchUserProfile("acc-1") } returns profile
        every { simklConnections.saveConnection(userId, profile, tokens) } returns savedId
        val done = service.complete(userId, attemptId) as ConnectionAuthorization.Completed
        assertThat(done.connectionId).isEqualTo(savedId)
    }

    @Test
    fun `cancel and deleteExpired delegate to delete queries`() {
        stubDelete(1)
        assertThat(service.cancel(userId, attemptId)).isTrue()
        stubDelete(3)
        assertThat(service.deleteExpired()).isEqualTo(3)
    }
}
