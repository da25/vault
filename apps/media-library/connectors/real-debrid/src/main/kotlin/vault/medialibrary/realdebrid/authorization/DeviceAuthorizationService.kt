package vault.medialibrary.realdebrid.authorization

import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import vault.medialibrary.concurrency.releaseOnFailure
import vault.medialibrary.connection.AuthorizedAccount
import vault.medialibrary.connection.LinkedAccountRepository
import vault.medialibrary.connection.authorization.ConnectionAuthorization
import vault.medialibrary.connection.authorization.DeviceCodeFlow
import vault.medialibrary.connection.authorization.ProviderAuthorizationHandler
import vault.medialibrary.crypto.EncryptedJson
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.realdebrid.RealDebridCredentials
import vault.medialibrary.realdebrid.authorization.DeviceAuthorizationState.Approved
import vault.medialibrary.realdebrid.authorization.DeviceAuthorizationState.Authorized
import vault.medialibrary.realdebrid.authorization.DeviceAuthorizationState.AwaitingApproval
import vault.medialibrary.realdebrid.client.DeviceCode
import vault.medialibrary.realdebrid.client.RealDebridClient
import vault.medialibrary.realdebrid.client.RealDebridOAuthClient
import vault.medialibrary.realdebrid.credentialContext
import java.time.Clock
import java.util.UUID

private val logger = KotlinLogging.logger {}

/** Links a Real-Debrid account to an authenticated app user through Real-Debrid's device flow. */
@Service
class DeviceAuthorizationService(
    private val oauth: RealDebridOAuthClient,
    private val client: RealDebridClient,
    private val attempts: DeviceAuthorizationRepository,
    private val states: DeviceAuthorizationStateCodec,
    private val credentials: EncryptedJson,
    private val connections: LinkedAccountRepository,
    private val transactions: TransactionTemplate,
    private val clock: Clock,
) : ProviderAuthorizationHandler {
    override val provider: ServiceProvider = ServiceProvider.real_debrid

    override fun start(userId: UUID, target: AuthorizedAccount?): ConnectionAuthorization.Pending {
        val device = oauth.start()
        val attempt = attempts.create(device, userId, target)
        logger.atInfo {
            message = "Device authorization instructions ready"
            payload = mapOf("attemptId" to attempt.id)
        }
        return pendingView(attempt, device)
    }

    override fun find(userId: UUID, attemptId: UUID): ConnectionAuthorization? {
        val saved = attempts.find(attemptId, userId) ?: return null
        return when (saved) {
            is DeviceAuthorizationAttempt.Completed -> completedView(saved, saved.connectionId)

            is DeviceAuthorizationAttempt.Pending -> pendingView(
                saved,
                states.decode(saved.state, saved.userId, saved.id).device,
            )
        }
    }

    override fun cancel(userId: UUID, attemptId: UUID): Boolean {
        val canceled = attempts.cancel(attemptId, userId)
        if (canceled) {
            logger.atInfo {
                message = "Pending device authorization canceled"
                payload = mapOf("attemptId" to attemptId)
            }
        }
        return canceled
    }

    override fun complete(userId: UUID, attemptId: UUID): ConnectionAuthorization? {
        val saved = attempts.find(attemptId, userId) ?: return null
        when (saved) {
            is DeviceAuthorizationAttempt.Completed -> {
                logger.atDebug {
                    message = "Device authorization completion receipt reused"
                    payload = mapOf("attemptId" to attemptId)
                }
                connections.requireOwned(userId, saved.connectionId)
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
                return pendingView(saved, states.decode(saved.state, saved.userId, saved.id).device)
            }
        logger.atDebug {
            message = "Device authorization poll claimed"
            payload = mapOf("attemptId" to attemptId)
        }
        val completed =
            releaseOnFailure(release = { attempts.release(attempt) }) {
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
        return pendingView(saved, states.decode(saved.state, saved.userId, saved.id).device)
    }

    private fun completeClaimed(attempt: ClaimedDeviceAuthorizationAttempt): ConnectionAuthorization.Completed? {
        val started = System.nanoTime()
        val authorized =
            when (val state = states.decode(attempt.state, attempt.userId, attempt.id)) {
                is Authorized -> state

                is Approved -> authorize(attempt, state)

                is AwaitingApproval -> {
                    val approved = oauth.credentials(state.device.deviceCode) ?: return null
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
            throw DeviceAuthorizationExpiredException(
                "Authorization token expired; cancel this attempt and start again",
            )
        }
        // Provider calls finish before the short write transaction begins.
        val account = client.user(authorized.tokens.accessToken)
        val secret =
            credentials.encrypt(
                RealDebridCredentials(authorized.credentials, authorized.tokens, authorized.tokensExpireAt),
                credentialContext(attempt.userId, account.id.toString()),
            )
        val connectionId =
            requireNotNull(
                transactions.execute {
                    attempt.target?.let { connections.lockReconnectTarget(it, provider, account.id.toString()) }
                    val linkedId =
                        connections.linkInventoryAccount(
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
        val tokens = oauth.authorize(state.credentials, state.device.deviceCode)
        val authorized =
            Authorized(state.device, state.credentials, tokens, clock.instant().plusSeconds(tokens.expiresIn))
        attempts.checkpoint(attempt, authorized)
        logger.atInfo {
            message = "Device token checkpoint saved"
            payload = mapOf("attemptId" to attempt.id)
        }
        return authorized
    }

    private fun pendingView(attempt: DeviceAuthorizationAttempt, device: DeviceCode): ConnectionAuthorization.Pending =
        ConnectionAuthorization.Pending(
            id = attempt.id,
            provider = ServiceProvider.real_debrid,
            expiresAt = attempt.expiresAt,
            flow =
            DeviceCodeFlow(
                userCode = device.userCode,
                verificationUrl = device.verificationUrl,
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
