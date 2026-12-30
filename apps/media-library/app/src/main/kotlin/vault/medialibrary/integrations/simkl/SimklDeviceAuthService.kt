package vault.medialibrary.integrations.simkl

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import vault.medialibrary.concurrency.releaseOnFailure
import vault.medialibrary.connection.AuthorizedAccount
import vault.medialibrary.connection.ConnectionBusyException
import vault.medialibrary.connection.LinkedAccountRepository
import vault.medialibrary.connection.ProviderNotConfiguredException
import vault.medialibrary.connection.authorization.AccountAuthorizationRepository
import vault.medialibrary.connection.authorization.AuthorizationAttempt
import vault.medialibrary.connection.authorization.ConnectionAuthorization
import vault.medialibrary.connection.authorization.DeviceCodeFlow
import vault.medialibrary.connection.authorization.ProviderAuthorizationHandler
import vault.medialibrary.crypto.EncryptedJson
import vault.medialibrary.crypto.EncryptionContext
import vault.medialibrary.crypto.UnreadablePayloadException
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.simkl.SimklProperties
import vault.medialibrary.simkl.account.SimklAccountClient
import vault.medialibrary.simkl.authorization.SimklDevicePollResult
import vault.medialibrary.simkl.authorization.SimklOAuthClient
import vault.medialibrary.watchlist.sync.SimklLinked
import java.net.URI
import java.util.UUID
import kotlin.uuid.Uuid
import kotlin.uuid.toJavaUuid

private const val SLOW_DOWN_INCREMENT_SECONDS = 5

class SimklDeviceSessionExpiredException : RuntimeException("Simkl authorization code expired. Start again.")

class SimklAuthorizationDeniedException : RuntimeException("Simkl authorization was denied.")

/** Plain class (not `data class`) so `deviceCode` never leaks in `toString()`. */
@JsonIgnoreProperties(ignoreUnknown = true)
class SimklDeviceSessionState(
    val deviceCode: String,
    val userCode: String,
    val verificationUrl: String,
)

/**
 * Simkl implementation of [ProviderAuthorizationHandler] backed by the shared [AccountAuthorizationRepository].
 * - Tink-encrypts `device_code` at rest with the user and attempt IDs and wipes it atomically on completion.
 * - Uses atomic Postgres lease claims so concurrent or multi-instance Cloud Run polls never race.
 * - Persists completion receipts (`account_id`) so retried `/complete` calls are idempotent.
 */
@Service
class SimklDeviceAuthService(
    private val authorizations: AccountAuthorizationRepository,
    private val codec: EncryptedJson,
    private val oauth: SimklOAuthClient,
    private val client: SimklAccountClient,
    private val simklConnections: SimklConnectionService,
    private val connections: LinkedAccountRepository,
    private val transactions: TransactionTemplate,
    private val events: ApplicationEventPublisher,
    private val settings: SimklProperties,
) : ProviderAuthorizationHandler {
    override val provider: ServiceProvider = ServiceProvider.simkl

    override fun start(userId: UUID, target: AuthorizedAccount?): ConnectionAuthorization.Pending {
        if (!oauth.isConfigured()) {
            throw ProviderNotConfiguredException()
        }
        val device = oauth.requestDeviceCode()
        val attemptId = Uuid.generateV7().toJavaUuid()
        val state = SimklDeviceSessionState(device.deviceCode, device.userCode, device.verificationUriComplete)
        val encryptedState = codec.encrypt(state, approvalContext(userId, attemptId))
        val created =
            authorizations.create(
                attemptId = attemptId,
                provider = ServiceProvider.simkl,
                userId = userId,
                encryptedState = encryptedState,
                expiresInSeconds = device.expiresInSeconds,
                pollIntervalSeconds = device.intervalSeconds,
                target = target,
            )
        return pendingView(created, state, device.intervalSeconds)
    }

    override fun find(userId: UUID, attemptId: UUID): ConnectionAuthorization? {
        val row = authorizations.find(ServiceProvider.simkl, userId, attemptId) ?: return null
        return toView(userId, row)
    }

    override fun complete(userId: UUID, attemptId: UUID): ConnectionAuthorization? {
        // PostgreSQL decides eligibility and ownership in one update.
        val claimed = authorizations.claim(provider, userId, attemptId, settings.authorizationLease)
            ?: return find(userId, attemptId)
        val leaseId = requireNotNull(claimed.leaseId)
        return releaseOnFailure(release = { authorizations.release(attemptId, leaseId) }) {
            if (!oauth.isConfigured()) {
                throw ProviderNotConfiguredException()
            }
            val state = decodeState(userId, claimed)
            when (val result = oauth.pollDeviceToken(state.deviceCode)) {
                SimklDevicePollResult.Pending -> {
                    val interval = claimed.pollIntervalSeconds
                    authorizations.updateNextPoll(attemptId, leaseId, interval)
                    pendingView(claimed, state, interval)
                }

                SimklDevicePollResult.SlowDown -> {
                    val slower = claimed.pollIntervalSeconds + SLOW_DOWN_INCREMENT_SECONDS
                    authorizations.updateNextPoll(attemptId, leaseId, slower)
                    pendingView(claimed, state, slower)
                }

                SimklDevicePollResult.Expired, SimklDevicePollResult.Denied -> {
                    if (!authorizations.terminatePoll(attemptId, leaseId)) {
                        throw ConnectionBusyException()
                    }
                    if (result == SimklDevicePollResult.Denied) {
                        throw SimklAuthorizationDeniedException()
                    }
                    throw SimklDeviceSessionExpiredException()
                }

                is SimklDevicePollResult.Approved -> link(claimed, result)
            }
        }
    }

    private fun link(claimed: AuthorizationAttempt, result: SimklDevicePollResult.Approved): ConnectionAuthorization {
        val userId = claimed.userId
        val leaseId = requireNotNull(claimed.leaseId)
        val profile = client.fetchUserProfile(result.tokens.accessToken)
        val connectionId =
            requireNotNull(
                transactions.execute {
                    claimed.target?.let { connections.lockReconnectTarget(it, provider, profile.accountId) }
                    val savedId = simklConnections.saveConnection(userId, profile, result.tokens)
                    if (!authorizations.complete(claimed.id, leaseId, savedId)) {
                        throw ConnectionBusyException()
                    }
                    events.publishEvent(SimklLinked(userId))
                    savedId
                },
            )
        return completedView(claimed, connectionId)
    }

    private fun completedView(row: AuthorizationAttempt, accountId: UUID) = ConnectionAuthorization.Completed(
        id = row.id,
        provider = provider,
        expiresAt = row.expiresAt,
        connectionId = accountId,
    )

    override fun cancel(userId: UUID, attemptId: UUID): Boolean =
        authorizations.cancel(ServiceProvider.simkl, userId, attemptId)

    private fun toView(userId: UUID, row: AuthorizationAttempt): ConnectionAuthorization {
        val accountId = row.accountId
        if (accountId != null) {
            return completedView(row, accountId)
        }
        return pendingView(row, decodeState(userId, row), row.pollIntervalSeconds)
    }

    private fun pendingView(
        row: AuthorizationAttempt,
        state: SimklDeviceSessionState,
        intervalSeconds: Int,
    ): ConnectionAuthorization.Pending = ConnectionAuthorization.Pending(
        id = row.id,
        provider = ServiceProvider.simkl,
        expiresAt = row.expiresAt,
        flow =
        DeviceCodeFlow(
            userCode = state.userCode,
            verificationUrl = URI.create(state.verificationUrl),
            pollIntervalSeconds = intervalSeconds,
        ),
    )

    private fun decodeState(userId: UUID, row: AuthorizationAttempt): SimklDeviceSessionState = try {
        codec.decrypt<SimklDeviceSessionState>(
            requireNotNull(row.state),
            approvalContext(userId, row.id),
        )
    } catch (_: UnreadablePayloadException) {
        throw SimklDeviceSessionExpiredException()
    }

    private fun approvalContext(userId: UUID, attemptId: UUID) = EncryptionContext("simkl:approval:$userId:$attemptId")
}
