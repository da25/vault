package vault.medialibrary.watchlist.simkl

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import org.jooq.DSLContext
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import vault.medialibrary.CredentialCodec
import vault.medialibrary.DomainException
import vault.medialibrary.connection.ConnectionAuthorization
import vault.medialibrary.connection.ConnectionNotFound
import vault.medialibrary.connection.ConnectionRepository
import vault.medialibrary.connection.DeviceCodeFlow
import vault.medialibrary.connection.ExpiredAuthorizationCleaner
import vault.medialibrary.connection.ProviderAuthorizationHandler
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.jooq.tables.records.SimklDeviceAuthorizationRecord
import vault.medialibrary.jooq.tables.references.SIMKL_DEVICE_AUTHORIZATION
import vault.medialibrary.simkl.SimklClient
import vault.medialibrary.simkl.SimklDevicePollResult
import vault.medialibrary.simkl.SimklOAuthClient
import vault.medialibrary.withLeaseCleanup
import java.net.URI
import java.time.Clock
import java.time.Duration
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

private const val SLOW_DOWN_INCREMENT_SECONDS = 5
private val POLL_LEASE_DURATION = Duration.ofSeconds(30)

class SimklNotConfiguredException :
    DomainException(HttpStatus.SERVICE_UNAVAILABLE, "Simkl watchlist is not configured")

class SimklDeviceSessionExpiredException :
    DomainException(HttpStatus.GONE, "Simkl authorization code expired. Start again.")

class SimklAuthorizationDeniedException : DomainException(HttpStatus.FORBIDDEN, "Simkl authorization was denied.")

/** Plain class (not `data class`) so `deviceCode` never leaks in `toString()`. */
@JsonIgnoreProperties(ignoreUnknown = true)
class SimklDeviceSessionState(
    val deviceCode: String,
    val userCode: String,
    val verificationUrl: String,
)

/**
 * Postgres-backed Simkl implementation of [ProviderAuthorizationHandler] plugged into Vault's generic
 * `/api/connection-authorizations` endpoint.
 * - Tink-encrypts `device_code` at rest (`simkl-device:<userId>` AAD).
 * - Uses atomic Postgres lease claims so concurrent or multi-instance Cloud Run polls never race.
 * - Persists completion receipts (`connection_id`) so retried `/complete` calls are idempotent.
 * - Implements [ExpiredAuthorizationCleaner] for automatic Temporal cleanup.
 */
@Service
class SimklDeviceAuthService(
    private val dsl: DSLContext,
    private val codec: CredentialCodec,
    private val oauth: SimklOAuthClient,
    private val client: SimklClient,
    private val simklConnections: SimklConnectionService,
    private val connections: ConnectionRepository,
    private val transactions: TransactionTemplate,
    private val clock: Clock = Clock.systemUTC(),
) : ProviderAuthorizationHandler,
    ExpiredAuthorizationCleaner {
    override val provider: ServiceProvider = ServiceProvider.simkl

    override fun start(userId: UUID, connectionId: UUID?): ConnectionAuthorization {
        if (!oauth.isConfigured()) {
            throw SimklNotConfiguredException()
        }
        if (connectionId != null) {
            val existing = connections.summary(userId, connectionId)
            if (existing.provider != ServiceProvider.simkl) {
                throw ConnectionNotFound()
            }
        }
        val device = oauth.requestDeviceCode()
        val now = clock.instant()
        val expiresAt = now.plusSeconds(device.expiresInSeconds)
        val nextPollAt = now.plusSeconds(device.intervalSeconds.toLong())
        val attemptId = UUID.randomUUID()
        val encryptedState =
            codec.encode(
                SimklDeviceSessionState(
                    deviceCode = device.deviceCode,
                    userCode = device.userCode,
                    verificationUrl = device.verificationUriComplete,
                ),
                associatedData(userId),
            )
        dsl
            .insertInto(SIMKL_DEVICE_AUTHORIZATION)
            .set(SIMKL_DEVICE_AUTHORIZATION.ID, attemptId)
            .set(SIMKL_DEVICE_AUTHORIZATION.USER_ID, userId)
            .set(SIMKL_DEVICE_AUTHORIZATION.STATE, encryptedState)
            .set(SIMKL_DEVICE_AUTHORIZATION.INTERVAL_SECONDS, device.intervalSeconds)
            .set(SIMKL_DEVICE_AUTHORIZATION.EXPIRES_AT, expiresAt.atOffset(ZoneOffset.UTC))
            .set(SIMKL_DEVICE_AUTHORIZATION.NEXT_POLL_AT, nextPollAt.atOffset(ZoneOffset.UTC))
            .execute()
        return ConnectionAuthorization.Pending(
            id = attemptId,
            provider = ServiceProvider.simkl,
            expiresAt = expiresAt,
            flow =
            DeviceCodeFlow(
                userCode = device.userCode,
                verificationUrl = URI.create(device.verificationUriComplete),
                pollIntervalSeconds = device.intervalSeconds,
            ),
        )
    }

    override fun find(userId: UUID, attemptId: UUID): ConnectionAuthorization? {
        val row = findValidRow(userId, attemptId) ?: return null
        return toView(userId, row)
    }

    override fun complete(userId: UUID, attemptId: UUID): ConnectionAuthorization? {
        val row = findValidRow(userId, attemptId) ?: return null
        val completedConnectionId = row.connectionId
        if (completedConnectionId != null) {
            return ConnectionAuthorization.Completed(
                id = attemptId,
                provider = ServiceProvider.simkl,
                expiresAt = requireNotNull(row.expiresAt).toInstant(),
                connectionId = completedConnectionId,
            )
        }
        val now = clock.instant()
        if (now.isBefore(requireNotNull(row.nextPollAt).toInstant())) {
            return toView(userId, row)
        }
        val claimed = claim(userId, attemptId, now) ?: return toView(userId, row)
        val leaseId = requireNotNull(claimed.leaseId)
        val state = decodeState(userId, claimed)
        return withLeaseCleanup(release = { releaseLease(attemptId, leaseId) }) {
            when (val result = oauth.pollDeviceToken(state.deviceCode)) {
                SimklDevicePollResult.Pending -> {
                    val interval = requireNotNull(claimed.intervalSeconds)
                    updateNextPoll(attemptId, leaseId, interval)
                    pendingView(claimed, state, interval)
                }

                SimklDevicePollResult.SlowDown -> {
                    val slower = requireNotNull(claimed.intervalSeconds) + SLOW_DOWN_INCREMENT_SECONDS
                    updateNextPoll(attemptId, leaseId, slower)
                    pendingView(claimed, state, slower)
                }

                SimklDevicePollResult.Expired -> {
                    deleteRow(userId, attemptId)
                    throw SimklDeviceSessionExpiredException()
                }

                SimklDevicePollResult.Denied -> {
                    deleteRow(userId, attemptId)
                    throw SimklAuthorizationDeniedException()
                }

                is SimklDevicePollResult.Approved -> {
                    val profile = client.fetchUserProfile(result.tokens.accessToken)
                    val connectionId =
                        requireNotNull(
                            transactions.execute {
                                val savedId = simklConnections.saveConnection(userId, profile, result.tokens)
                                dsl
                                    .update(SIMKL_DEVICE_AUTHORIZATION)
                                    .set(SIMKL_DEVICE_AUTHORIZATION.CONNECTION_ID, savedId)
                                    .setNull(SIMKL_DEVICE_AUTHORIZATION.LEASE_ID)
                                    .setNull(SIMKL_DEVICE_AUTHORIZATION.LEASE_UNTIL)
                                    .where(
                                        SIMKL_DEVICE_AUTHORIZATION.ID
                                            .eq(attemptId)
                                            .and(SIMKL_DEVICE_AUTHORIZATION.LEASE_ID.eq(leaseId)),
                                    ).execute()
                                savedId
                            },
                        )
                    ConnectionAuthorization.Completed(
                        id = attemptId,
                        provider = ServiceProvider.simkl,
                        expiresAt = requireNotNull(claimed.expiresAt).toInstant(),
                        connectionId = connectionId,
                    )
                }
            }
        }
    }

    override fun cancel(userId: UUID, attemptId: UUID): Boolean = deleteRow(userId, attemptId) > 0

    override fun deleteExpired(): Int {
        val now = clock.instant().atOffset(ZoneOffset.UTC)
        return dsl
            .deleteFrom(SIMKL_DEVICE_AUTHORIZATION)
            .where(SIMKL_DEVICE_AUTHORIZATION.EXPIRES_AT.le(now))
            .execute()
    }

    private fun findValidRow(userId: UUID, attemptId: UUID): SimklDeviceAuthorizationRecord? {
        val now = clock.instant().atOffset(ZoneOffset.UTC)
        return dsl
            .selectFrom(SIMKL_DEVICE_AUTHORIZATION)
            .where(
                SIMKL_DEVICE_AUTHORIZATION.ID
                    .eq(attemptId)
                    .and(SIMKL_DEVICE_AUTHORIZATION.USER_ID.eq(userId))
                    .and(SIMKL_DEVICE_AUTHORIZATION.EXPIRES_AT.gt(now)),
            ).fetchOne()
    }

    private fun claim(userId: UUID, attemptId: UUID, now: java.time.Instant): SimklDeviceAuthorizationRecord? {
        val leaseId = UUID.randomUUID()
        val nowUtc = now.atOffset(ZoneOffset.UTC)
        val leaseUntil = now.plus(POLL_LEASE_DURATION).atOffset(ZoneOffset.UTC)
        return dsl
            .update(SIMKL_DEVICE_AUTHORIZATION)
            .set(SIMKL_DEVICE_AUTHORIZATION.LEASE_ID, leaseId)
            .set(SIMKL_DEVICE_AUTHORIZATION.LEASE_UNTIL, leaseUntil)
            .where(
                SIMKL_DEVICE_AUTHORIZATION.ID
                    .eq(attemptId)
                    .and(SIMKL_DEVICE_AUTHORIZATION.USER_ID.eq(userId))
                    .and(SIMKL_DEVICE_AUTHORIZATION.CONNECTION_ID.isNull)
                    .and(SIMKL_DEVICE_AUTHORIZATION.EXPIRES_AT.gt(nowUtc))
                    .and(SIMKL_DEVICE_AUTHORIZATION.NEXT_POLL_AT.le(nowUtc))
                    .and(
                        SIMKL_DEVICE_AUTHORIZATION.LEASE_UNTIL
                            .isNull
                            .or(SIMKL_DEVICE_AUTHORIZATION.LEASE_UNTIL.le(nowUtc)),
                    ),
            ).returning()
            .fetchOne()
    }

    private fun updateNextPoll(attemptId: UUID, leaseId: UUID, intervalSeconds: Int) {
        val nextPoll = clock.instant().plusSeconds(intervalSeconds.toLong()).atOffset(ZoneOffset.UTC)
        dsl
            .update(SIMKL_DEVICE_AUTHORIZATION)
            .set(SIMKL_DEVICE_AUTHORIZATION.INTERVAL_SECONDS, intervalSeconds)
            .set(SIMKL_DEVICE_AUTHORIZATION.NEXT_POLL_AT, nextPoll)
            .setNull(SIMKL_DEVICE_AUTHORIZATION.LEASE_ID)
            .setNull(SIMKL_DEVICE_AUTHORIZATION.LEASE_UNTIL)
            .where(
                SIMKL_DEVICE_AUTHORIZATION.ID
                    .eq(attemptId)
                    .and(SIMKL_DEVICE_AUTHORIZATION.LEASE_ID.eq(leaseId)),
            ).execute()
    }

    private fun releaseLease(attemptId: UUID, leaseId: UUID) {
        dsl
            .update(SIMKL_DEVICE_AUTHORIZATION)
            .setNull(SIMKL_DEVICE_AUTHORIZATION.LEASE_ID)
            .setNull(SIMKL_DEVICE_AUTHORIZATION.LEASE_UNTIL)
            .where(
                SIMKL_DEVICE_AUTHORIZATION.ID
                    .eq(attemptId)
                    .and(SIMKL_DEVICE_AUTHORIZATION.LEASE_ID.eq(leaseId)),
            ).execute()
    }

    private fun deleteRow(userId: UUID, attemptId: UUID): Int = dsl
        .deleteFrom(SIMKL_DEVICE_AUTHORIZATION)
        .where(
            SIMKL_DEVICE_AUTHORIZATION.ID
                .eq(attemptId)
                .and(SIMKL_DEVICE_AUTHORIZATION.USER_ID.eq(userId))
                .and(SIMKL_DEVICE_AUTHORIZATION.CONNECTION_ID.isNull),
        ).execute()

    private fun toView(userId: UUID, row: SimklDeviceAuthorizationRecord): ConnectionAuthorization {
        val connectionId = row.connectionId
        if (connectionId != null) {
            return ConnectionAuthorization.Completed(
                id = requireNotNull(row.id),
                provider = ServiceProvider.simkl,
                expiresAt = requireNotNull(row.expiresAt).toInstant(),
                connectionId = connectionId,
            )
        }
        return pendingView(row, decodeState(userId, row), requireNotNull(row.intervalSeconds))
    }

    private fun pendingView(
        row: SimklDeviceAuthorizationRecord,
        state: SimklDeviceSessionState,
        intervalSeconds: Int,
    ): ConnectionAuthorization.Pending = ConnectionAuthorization.Pending(
        id = requireNotNull(row.id),
        provider = ServiceProvider.simkl,
        expiresAt = requireNotNull(row.expiresAt).toInstant(),
        flow =
        DeviceCodeFlow(
            userCode = state.userCode,
            verificationUrl = URI.create(state.verificationUrl),
            pollIntervalSeconds = intervalSeconds,
        ),
    )

    private fun decodeState(userId: UUID, row: SimklDeviceAuthorizationRecord): SimklDeviceSessionState =
        codec.decode(requireNotNull(row.state), SimklDeviceSessionState::class.java, associatedData(userId))

    private fun associatedData(userId: UUID): ByteArray = "simkl-device:$userId".toByteArray(Charsets.UTF_8)
}
