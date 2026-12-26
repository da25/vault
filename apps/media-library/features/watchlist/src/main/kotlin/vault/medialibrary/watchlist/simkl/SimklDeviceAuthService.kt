package vault.medialibrary.watchlist.simkl

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import vault.medialibrary.CredentialCodec
import vault.medialibrary.DomainException
import vault.medialibrary.connection.AccountAuthorizationRepository
import vault.medialibrary.connection.ConnectionAuthorization
import vault.medialibrary.connection.ConnectionBusy
import vault.medialibrary.connection.ConnectionNotFound
import vault.medialibrary.connection.ConnectionRepository
import vault.medialibrary.connection.DeviceCodeFlow
import vault.medialibrary.connection.ProviderAuthorizationHandler
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.jooq.tables.records.AccountAuthorizationRecord
import vault.medialibrary.simkl.SimklClient
import vault.medialibrary.simkl.SimklDevicePollResult
import vault.medialibrary.simkl.SimklOAuthClient
import vault.medialibrary.withLeaseCleanup
import java.net.URI
import java.time.Clock
import java.time.Duration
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
 * Simkl implementation of [ProviderAuthorizationHandler] backed by the shared [AccountAuthorizationRepository].
 * - Tink-encrypts `device_code` at rest (`simkl-device:<userId>` AAD) and wipes it atomically on completion.
 * - Uses atomic Postgres lease claims so concurrent or multi-instance Cloud Run polls never race.
 * - Persists completion receipts (`account_id`) so retried `/complete` calls are idempotent.
 */
@Service
class SimklDeviceAuthService(
    private val authorizations: AccountAuthorizationRepository,
    private val codec: CredentialCodec,
    private val oauth: SimklOAuthClient,
    private val client: SimklClient,
    private val simklConnections: SimklConnectionService,
    private val connections: ConnectionRepository,
    private val transactions: TransactionTemplate,
    private val clock: Clock = Clock.systemUTC(),
) : ProviderAuthorizationHandler {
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
        val encryptedState =
            codec.encode(
                SimklDeviceSessionState(
                    deviceCode = device.deviceCode,
                    userCode = device.userCode,
                    verificationUrl = device.verificationUriComplete,
                ),
                associatedData(userId),
            )
        val created =
            authorizations.create(
                provider = ServiceProvider.simkl,
                userId = userId,
                encryptedState = encryptedState,
                expiresInSeconds = device.expiresInSeconds,
                pollIntervalSeconds = device.intervalSeconds,
            )
        return ConnectionAuthorization.Pending(
            id = requireNotNull(created.id),
            provider = ServiceProvider.simkl,
            expiresAt = requireNotNull(created.expiresAt).toInstant(),
            flow =
            DeviceCodeFlow(
                userCode = device.userCode,
                verificationUrl = URI.create(device.verificationUriComplete),
                pollIntervalSeconds = device.intervalSeconds,
            ),
        )
    }

    override fun find(userId: UUID, attemptId: UUID): ConnectionAuthorization? {
        val row = authorizations.find(ServiceProvider.simkl, userId, attemptId) ?: return null
        return toView(userId, row)
    }

    override fun complete(userId: UUID, attemptId: UUID): ConnectionAuthorization? {
        val row = authorizations.find(ServiceProvider.simkl, userId, attemptId) ?: return null
        val completedAccountId = row.accountId
        if (completedAccountId != null) {
            return ConnectionAuthorization.Completed(
                id = attemptId,
                provider = ServiceProvider.simkl,
                expiresAt = requireNotNull(row.expiresAt).toInstant(),
                connectionId = completedAccountId,
            )
        }
        val now = clock.instant()
        if (now.isBefore(requireNotNull(row.nextPollAt).toInstant())) {
            return toView(userId, row)
        }
        val claimed = authorizations.claim(ServiceProvider.simkl, userId, attemptId, POLL_LEASE_DURATION)
            ?: return toView(userId, row)
        val leaseId = requireNotNull(claimed.leaseId)
        val state = decodeState(userId, claimed)
        return withLeaseCleanup(release = { authorizations.release(attemptId, leaseId) }) {
            when (val result = oauth.pollDeviceToken(state.deviceCode)) {
                SimklDevicePollResult.Pending -> {
                    val interval = requireNotNull(claimed.pollIntervalSeconds)
                    authorizations.updateNextPoll(attemptId, leaseId, interval)
                    pendingView(claimed, state, interval)
                }

                SimklDevicePollResult.SlowDown -> {
                    val slower = requireNotNull(claimed.pollIntervalSeconds) + SLOW_DOWN_INCREMENT_SECONDS
                    authorizations.updateNextPoll(attemptId, leaseId, slower)
                    pendingView(claimed, state, slower)
                }

                SimklDevicePollResult.Expired -> {
                    authorizations.cancel(ServiceProvider.simkl, userId, attemptId)
                    throw SimklDeviceSessionExpiredException()
                }

                SimklDevicePollResult.Denied -> {
                    authorizations.cancel(ServiceProvider.simkl, userId, attemptId)
                    throw SimklAuthorizationDeniedException()
                }

                is SimklDevicePollResult.Approved -> {
                    val profile = client.fetchUserProfile(result.tokens.accessToken)
                    val connectionId =
                        requireNotNull(
                            transactions.execute {
                                val savedId = simklConnections.saveConnection(userId, profile, result.tokens)
                                if (!authorizations.complete(attemptId, leaseId, savedId)) {
                                    throw ConnectionBusy()
                                }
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

    override fun cancel(userId: UUID, attemptId: UUID): Boolean =
        authorizations.cancel(ServiceProvider.simkl, userId, attemptId)

    private fun toView(userId: UUID, row: AccountAuthorizationRecord): ConnectionAuthorization {
        val accountId = row.accountId
        if (accountId != null) {
            return ConnectionAuthorization.Completed(
                id = requireNotNull(row.id),
                provider = ServiceProvider.simkl,
                expiresAt = requireNotNull(row.expiresAt).toInstant(),
                connectionId = accountId,
            )
        }
        return pendingView(row, decodeState(userId, row), requireNotNull(row.pollIntervalSeconds))
    }

    private fun pendingView(
        row: AccountAuthorizationRecord,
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

    private fun decodeState(userId: UUID, row: AccountAuthorizationRecord): SimklDeviceSessionState =
        codec.decode(requireNotNull(row.state), SimklDeviceSessionState::class.java, associatedData(userId))

    private fun associatedData(userId: UUID): ByteArray = "simkl-device:$userId".toByteArray(Charsets.UTF_8)
}
