package vault.medialibrary.realdebrid

import io.github.oshai.kotlinlogging.KotlinLogging
import io.swagger.v3.oas.annotations.media.DiscriminatorMapping
import io.swagger.v3.oas.annotations.media.Schema
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import vault.medialibrary.CredentialCodec
import vault.medialibrary.connection.ConnectionNotFound
import vault.medialibrary.connection.ConnectionRepository
import vault.medialibrary.connection.ProviderAuthFlow
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.realdebrid.DeviceAuthorizationState.Approved
import vault.medialibrary.realdebrid.DeviceAuthorizationState.Authorized
import vault.medialibrary.realdebrid.DeviceAuthorizationState.AwaitingApproval
import vault.medialibrary.withLeaseCleanup
import java.net.URI
import java.time.Clock
import java.time.Instant
import java.util.UUID

private val logger = KotlinLogging.logger {}

enum class ConnectionAuthorizationStatus {
    PENDING,
    COMPLETED,
}

data class DeviceCodeFlow(
    val type: ProviderAuthFlow = ProviderAuthFlow.DEVICE_CODE,
    val userCode: String,
    val verificationUrl: URI,
    val pollIntervalSeconds: Int,
)

@Schema(
    oneOf = [ConnectionAuthorization.Pending::class, ConnectionAuthorization.Completed::class],
    discriminatorProperty = "status",
    discriminatorMapping = [
        DiscriminatorMapping(value = "PENDING", schema = ConnectionAuthorization.Pending::class),
        DiscriminatorMapping(value = "COMPLETED", schema = ConnectionAuthorization.Completed::class),
    ],
)
sealed interface ConnectionAuthorization {
    val id: UUID
    val provider: ServiceProvider
    val status: ConnectionAuthorizationStatus
    val expiresAt: Instant

    data class Pending(
        override val id: UUID,
        override val provider: ServiceProvider,
        override val expiresAt: Instant,
        val flow: DeviceCodeFlow,
    ) : ConnectionAuthorization {
        @get:Schema(allowableValues = ["PENDING"])
        override val status: ConnectionAuthorizationStatus = ConnectionAuthorizationStatus.PENDING
    }

    data class Completed(
        override val id: UUID,
        override val provider: ServiceProvider,
        override val expiresAt: Instant,
        val connectionId: UUID,
    ) : ConnectionAuthorization {
        @get:Schema(allowableValues = ["COMPLETED"])
        override val status: ConnectionAuthorizationStatus = ConnectionAuthorizationStatus.COMPLETED
    }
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
    fun start(userId: UUID, connectionId: UUID? = null): ConnectionAuthorization {
        if (connectionId != null) {
            val existing = connections.summary(userId, connectionId)
            if (existing.provider != ServiceProvider.real_debrid) {
                throw ConnectionNotFound()
            }
        }
        val attempt = attempts.create(provider.start(), userId)
        val state = states.decode(attempt.state)
        logger.atInfo {
            message = "Device authorization instructions ready"
            payload = mapOf("attemptId" to attempt.id)
        }
        return pendingView(attempt, state)
    }

    fun get(userId: UUID, attemptId: UUID): ConnectionAuthorization {
        val saved =
            attempts.find(attemptId, userId)
                ?: throw DeviceAuthorizationExpired("Authorization expired or not found; start again")
        return when (saved) {
            is DeviceAuthorizationAttempt.Completed -> completedView(saved, saved.connectionId)
            is DeviceAuthorizationAttempt.Pending -> pendingView(saved, states.decode(saved.state))
        }
    }

    fun cancel(userId: UUID, attemptId: UUID) {
        attempts.cancel(attemptId, userId)
        logger.atInfo {
            message = "Pending device authorization canceled"
            payload = mapOf("attemptId" to attemptId)
        }
    }

    fun complete(userId: UUID, attemptId: UUID): ConnectionAuthorization {
        val saved =
            attempts.find(attemptId, userId) ?: throw DeviceAuthorizationExpired("Authorization expired; start again")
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
