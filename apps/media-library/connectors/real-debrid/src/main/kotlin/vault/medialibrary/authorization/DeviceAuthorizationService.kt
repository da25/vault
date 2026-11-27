package vault.medialibrary.authorization

import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import vault.medialibrary.authorization.DeviceAuthorizationState.Approved
import vault.medialibrary.authorization.DeviceAuthorizationState.Authorized
import vault.medialibrary.authorization.DeviceAuthorizationState.AwaitingApproval
import vault.medialibrary.connection.ConnectionRepository
import vault.medialibrary.connection.ConnectionSummary
import vault.medialibrary.credentials.CredentialCodec
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.provider.realdebrid.RealDebridClient
import vault.medialibrary.provider.realdebrid.RealDebridCredentials
import vault.medialibrary.withLeaseCleanup
import java.net.URI
import java.time.Clock
import java.time.Instant
import java.util.UUID

private val logger = KotlinLogging.logger {}

data class DeviceAuthorization(
    val id: UUID,
    val userCode: String,
    val verificationUrl: URI,
    val expiresAt: Instant,
    val interval: Int,
)

sealed interface DeviceAuthorizationCompletion {
    data class Pending(val retryAfter: Int) : DeviceAuthorizationCompletion

    data class Completed(val connection: ConnectionSummary) : DeviceAuthorizationCompletion
}

/** Links a Real-Debrid account to an authenticated app user through Real-Debrid's device flow. */
@Service
class DeviceAuthorizationService(
    private val provider: RealDebridClient,
    private val attempts: DeviceAuthorizationRepository,
    private val states: DeviceAuthorizationStateCodec,
    private val credentials: CredentialCodec,
    private val connections: ConnectionRepository,
    private val transactions: TransactionTemplate,
    private val clock: Clock = Clock.systemUTC(),
) {
    fun start(userId: UUID): DeviceAuthorization {
        val attempt = attempts.create(provider.start(), userId)
        val state = states.decode(attempt.state)
        logger.atInfo {
            message = "Device authorization instructions ready"
            payload = mapOf("attemptId" to attempt.id)
        }
        return DeviceAuthorization(
            id = attempt.id,
            userCode = state.device.userCode,
            verificationUrl = state.device.verificationUrl,
            expiresAt = attempt.expiresAt,
            interval = attempt.interval,
        )
    }

    fun cancel(userId: UUID, attemptId: UUID) {
        attempts.cancel(attemptId, userId)
        logger.atInfo {
            message = "Pending device authorization canceled"
            payload = mapOf("attemptId" to attemptId)
        }
    }

    fun complete(userId: UUID, attemptId: UUID): DeviceAuthorizationCompletion {
        val saved =
            attempts.find(attemptId, userId) ?: throw DeviceAuthorizationExpired("Authorization expired; start again")
        when (saved) {
            is DeviceAuthorizationAttempt.Completed -> {
                logger.atDebug {
                    message = "Device authorization completion receipt reused"
                    payload = mapOf("attemptId" to attemptId)
                }
                return DeviceAuthorizationCompletion.Completed(connections.summary(userId, saved.connectionId))
            }

            is DeviceAuthorizationAttempt.Pending -> Unit
        }
        val attempt =
            attempts.claim(attemptId, userId) ?: run {
                logger.atDebug {
                    message = "Device authorization poll deferred"
                    payload = mapOf("attemptId" to attemptId, "retryAfter" to saved.interval)
                }
                return DeviceAuthorizationCompletion.Pending(saved.interval)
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
        return DeviceAuthorizationCompletion.Pending(attempt.interval)
    }

    private fun completeClaimed(attempt: ClaimedDeviceAuthorizationAttempt): DeviceAuthorizationCompletion.Completed? {
        val started = System.nanoTime()
        val authorized =
            when (val state = states.decode(attempt.state)) {
                is Authorized -> state

                is Approved -> authorize(attempt, state)

                is AwaitingApproval -> {
                    val approved = provider.credentials(state.device.deviceCode) ?: return null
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
        val account = provider.user(authorized.tokens.accessToken)
        val secret =
            credentials.encode(
                RealDebridCredentials(authorized.credentials, authorized.tokens, authorized.tokensExpireAt),
            )
        val connection =
            requireNotNull(
                transactions.execute {
                    val connectionId =
                        connections.connectDebrid(
                            provider = ServiceProvider.real_debrid,
                            userId = attempt.userId,
                            externalAccountId = account.id.toString(),
                            credentials = secret,
                        )
                    attempts.complete(attempt, connectionId)
                    connections.summary(attempt.userId, connectionId)
                },
            )
        logger.atInfo {
            message = "Device authorization committed"
            payload = mapOf("attemptId" to attempt.id, "durationMs" to (System.nanoTime() - started) / 1_000_000)
        }
        return DeviceAuthorizationCompletion.Completed(connection)
    }

    private fun authorize(attempt: ClaimedDeviceAuthorizationAttempt, state: Approved): Authorized {
        val tokens = provider.authorize(state.credentials, state.device.deviceCode)
        val authorized =
            Authorized(state.device, state.credentials, tokens, clock.instant().plusSeconds(tokens.expiresIn))
        attempts.checkpoint(attempt, authorized)
        logger.atInfo {
            message = "Device token checkpoint saved"
            payload = mapOf("attemptId" to attempt.id)
        }
        return authorized
    }
}
