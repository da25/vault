package vault.medialibrary.realdebrid

import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import vault.medialibrary.CredentialCodec
import vault.medialibrary.connection.ConnectionAuthorization
import vault.medialibrary.connection.ConnectionNotFound
import vault.medialibrary.connection.ConnectionRepository
import vault.medialibrary.connection.DeviceCodeFlow
import vault.medialibrary.connection.ProviderAuthorizationHandler
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.realdebrid.DeviceAuthorizationState.Approved
import vault.medialibrary.realdebrid.DeviceAuthorizationState.Authorized
import vault.medialibrary.realdebrid.DeviceAuthorizationState.AwaitingApproval
import vault.medialibrary.withLeaseCleanup
import java.time.Clock
import java.util.UUID

private val logger = KotlinLogging.logger {}

/** Links a Real-Debrid account to an authenticated app user through Real-Debrid's device flow. */
@Service
class DeviceAuthorizationService(
    private val client: RealDebridClient,
    private val attempts: DeviceAuthorizationRepository,
    private val states: DeviceAuthorizationStateCodec,
    private val credentials: CredentialCodec,
    private val connections: ConnectionRepository,
    private val transactions: TransactionTemplate,
    private val clock: Clock = Clock.systemUTC(),
) : ProviderAuthorizationHandler {
    override val provider: ServiceProvider = ServiceProvider.real_debrid

    override fun start(userId: UUID, connectionId: UUID?): ConnectionAuthorization {
        if (connectionId != null) {
            val existing = connections.summary(userId, connectionId)
            if (existing.provider != ServiceProvider.real_debrid) {
                throw ConnectionNotFound()
            }
        }
        val attempt = attempts.create(client.start(), userId)
        val state = states.decode(attempt.state)
        logger.atInfo {
            message = "Device authorization instructions ready"
            payload = mapOf("attemptId" to attempt.id)
        }
        return pendingView(attempt, state)
    }

    override fun find(userId: UUID, attemptId: UUID): ConnectionAuthorization? {
        val saved = attempts.find(attemptId, userId) ?: return null
        return when (saved) {
            is DeviceAuthorizationAttempt.Completed -> completedView(saved, saved.connectionId)
            is DeviceAuthorizationAttempt.Pending -> pendingView(saved, states.decode(saved.state))
        }
    }

    fun get(userId: UUID, attemptId: UUID): ConnectionAuthorization =
        find(userId, attemptId) ?: throw DeviceAuthorizationExpired("Authorization expired or not found; start again")

    override fun cancel(userId: UUID, attemptId: UUID): Boolean {
        val existed = attempts.find(attemptId, userId) != null
        attempts.cancel(attemptId, userId)
        if (existed) {
            logger.atInfo {
                message = "Pending device authorization canceled"
                payload = mapOf("attemptId" to attemptId)
            }
        }
        return existed
    }

    override fun complete(userId: UUID, attemptId: UUID): ConnectionAuthorization? {
        val saved = attempts.find(attemptId, userId) ?: return null
        when (saved) {
            is DeviceAuthorizationAttempt.Completed -> {
                logger.atDebug {
                    message = "Device authorization completion receipt reused"
                    payload = mapOf("attemptId" to attemptId)
                }
                connections.summary(userId, saved.connectionId)
                return completedView(saved, saved.connectionId)
            }

            is DeviceAuthorizationAttempt.Pending -> Unit
        }
        val attempt =
            attempts.claim(attemptId, userId) ?: run {
                logger.atDebug {
                    message = "Device authorization poll deferred"
                    payload = mapOf("attemptId" to attemptId, "retryAfter" to saved.interval)
                }
                return pendingView(saved, states.decode(saved.state))
            }
        logger.atDebug {
            message = "Device authorization poll claimed"
            payload = mapOf("attemptId" to attemptId)
        }
        val completed =
            withLeaseCleanup(release = { attempts.release(attempt) }) {
                try {
                    completeClaimed(attempt)
                } catch (error: Exception) {
                    // Exception text/cause can contain provider URLs, credentials or personal profile data.
                    logger.atWarn {
                        message = "Device authorization attempt failed"
                        payload = mapOf("attemptId" to attemptId, "failureType" to error.javaClass.simpleName)
                    }
                    throw error
                }
            }
        // Completion atomically clears the lease. Pending approval still needs a release.
        if (completed != null) {
            return completed
        }
        attempts.release(attempt)
        return pendingView(saved, states.decode(saved.state))
    }

    private fun completeClaimed(attempt: ClaimedDeviceAuthorizationAttempt): ConnectionAuthorization.Completed? {
        val started = System.nanoTime()
        val authorized =
            when (val state = states.decode(attempt.state)) {
                is Authorized -> state

                is Approved -> authorize(attempt, state)

                is AwaitingApproval -> {
                    val approved = client.credentials(state.device.deviceCode) ?: return null
                    val checkpoint = Approved(state.device, approved)
                    attempts.checkpoint(attempt, checkpoint)
                    logger.atInfo {
                        message = "Device approval checkpoint saved"
                        payload = mapOf("attemptId" to attempt.id)
                    }
                    authorize(attempt, checkpoint)
                }
            }
        if (!authorized.tokensExpireAt.isAfter(clock.instant())) {
            throw DeviceAuthorizationExpired("Authorization token expired; cancel this attempt and start again")
        }
        // Provider calls finish before the short write transaction begins.
        val account = client.user(authorized.tokens.accessToken)
        val secret =
            credentials.encode(
                RealDebridCredentials(authorized.credentials, authorized.tokens, authorized.tokensExpireAt),
            )
        val connectionId =
            requireNotNull(
                transactions.execute {
                    val linkedId =
                        connections.connectDebrid(
                            provider = ServiceProvider.real_debrid,
                            userId = attempt.userId,
                            externalAccountId = account.id.toString(),
                            credentials = secret,
                        )
                    attempts.complete(attempt, linkedId)
                    linkedId
                },
            )
        logger.atInfo {
            message = "Device authorization committed"
            payload = mapOf("attemptId" to attempt.id, "durationMs" to (System.nanoTime() - started) / 1_000_000)
        }
        return ConnectionAuthorization.Completed(
            id = attempt.id,
            provider = ServiceProvider.real_debrid,
            connectionId = connectionId,
            expiresAt = attempt.expiresAt,
        )
    }

    private fun authorize(attempt: ClaimedDeviceAuthorizationAttempt, state: Approved): Authorized {
        val tokens = client.authorize(state.credentials, state.device.deviceCode)
        val authorized =
            Authorized(state.device, state.credentials, tokens, clock.instant().plusSeconds(tokens.expiresIn))
        attempts.checkpoint(attempt, authorized)
        logger.atInfo {
            message = "Device token checkpoint saved"
            payload = mapOf("attemptId" to attempt.id)
        }
        return authorized
    }

    private fun pendingView(
        attempt: DeviceAuthorizationAttempt,
        state: DeviceAuthorizationState,
    ): ConnectionAuthorization.Pending = ConnectionAuthorization.Pending(
        id = attempt.id,
        provider = ServiceProvider.real_debrid,
        expiresAt = attempt.expiresAt,
        flow =
        DeviceCodeFlow(
            userCode = state.device.userCode,
            verificationUrl = state.device.verificationUrl,
            pollIntervalSeconds = attempt.interval,
        ),
    )

    private fun completedView(
        attempt: DeviceAuthorizationAttempt,
        connectionId: UUID,
    ): ConnectionAuthorization.Completed = ConnectionAuthorization.Completed(
        id = attempt.id,
        provider = ServiceProvider.real_debrid,
        connectionId = connectionId,
        expiresAt = attempt.expiresAt,
    )
}
