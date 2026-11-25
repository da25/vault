package vault.medialibrary.login

import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.security.access.AccessDeniedException
import org.springframework.stereotype.Service
import vault.medialibrary.identity.AppUser
import vault.medialibrary.identity.UserRepository
import vault.medialibrary.provider.realdebrid.RealDebridClient
import vault.medialibrary.security.AccountAccessPolicy
import vault.medialibrary.security.AppPrincipal
import java.net.URI
import java.time.Instant
import java.util.UUID

private val logger = KotlinLogging.logger {}

data class DeviceInstructions(val userCode: String, val verificationUrl: URI, val expiresAt: Instant, val interval: Int)
data class StartedLogin(val attemptId: UUID, val instructions: DeviceInstructions)

sealed interface LoginCompletion {
    data class Pending(val retryAfter: Int) : LoginCompletion
    data class SignedIn(val user: AppUser, val principal: AppPrincipal) : LoginCompletion
}

@Service
class DeviceLoginService(
    private val provider: RealDebridClient,
    private val attempts: DeviceLoginRepository,
    private val codec: LoginStateCodec,
    private val users: UserRepository,
    private val access: AccountAccessPolicy,
) {
    fun start(existingAttemptId: UUID?): StartedLogin {
        val attempt = existingAttemptId?.let(attempts::find) ?: attempts.create(provider.start())
        if (attempt.userId != null) throw LoginConflict("Complete the existing login first")
        val state = codec.decode(requireNotNull(attempt.state))
        logger.atInfo {
            message = "Device login instructions ready"
            payload = mapOf("attemptId" to attempt.id)
        }
        return StartedLogin(
            attempt.id,
            DeviceInstructions(
                state.device.userCode,
                state.device.verificationUrl,
                attempt.expiresAt,
                attempt.interval,
            ),
        )
    }

    fun cancel(attemptId: UUID?) {
        attemptId?.let {
            attempts.cancel(it)
            logger.atInfo {
                message = "Pending device login canceled"
                payload = mapOf("attemptId" to it)
            }
        }
    }

    fun complete(attemptId: UUID?): LoginCompletion {
        val id = attemptId ?: throw LoginExpired("Start a Real-Debrid login first")
        val saved = attempts.find(id) ?: throw LoginExpired("Login expired; start again")
        saved.userId?.let { userId ->
            val user = users.find(userId) ?: throw AccessDeniedException("Local identity no longer exists")
            val accountId = attempts.accountId(userId) ?: throw AccessDeniedException("Connection no longer exists")
            access.requireAllowed(accountId)
            logger.atDebug {
                message = "Device login completion receipt reused"
                payload = mapOf("attemptId" to id)
            }
            return signedIn(user, accountId)
        }
        val attempt = attempts.claim(id) ?: run {
            logger.atDebug {
                message = "Device login poll deferred"
                payload = mapOf("attemptId" to id, "retryAfter" to saved.interval)
            }
            return LoginCompletion.Pending(saved.interval)
        }
        logger.atDebug {
            message = "Device login poll claimed"
            payload = mapOf("attemptId" to id)
        }
        try {
            val started = System.nanoTime()
            val state = codec.decode(requireNotNull(attempt.state))
            val authorized = when (state) {
                is Authorized -> state

                is Approved -> authorize(attempt, state)

                is AwaitingApproval -> {
                    val credentials = provider.credentials(state.device.deviceCode)
                        ?: return LoginCompletion.Pending(attempt.interval)
                    val approved = Approved(state.device, credentials)
                    attempts.checkpoint(attempt, approved)
                    logger.atInfo {
                        message = "Device approval checkpoint saved"
                        payload = mapOf("attemptId" to id)
                    }
                    authorize(attempt, approved)
                }
            }
            if (!authorized.tokensExpireAt.isAfter(Instant.now())) {
                throw LoginExpired("Login token expired; cancel this attempt and start again")
            }
            val user = provider.user(authorized.tokens.accessToken)
            access.requireAllowed(user.id)
            val result = signedIn(attempts.complete(attempt, user, authorized), user.id)
            logger.atInfo {
                message = "Device login committed"
                payload = mapOf("attemptId" to id, "durationMs" to (System.nanoTime() - started) / 1_000_000)
            }
            return result
        } catch (error: Exception) {
            // Exception text/cause can contain provider URLs, credentials or personal profile data.
            logger.atWarn {
                message = "Device login attempt failed"
                payload = mapOf("attemptId" to id, "failureType" to error.javaClass.simpleName)
            }
            throw error
        } finally {
            attempts.release(attempt)
        }
    }

    private fun authorize(attempt: LoginAttempt, state: Approved): Authorized {
        val tokens = provider.authorize(state.credentials, state.device.deviceCode)
        val authorized =
            Authorized(state.device, state.credentials, tokens, Instant.now().plusSeconds(tokens.expiresIn))
        attempts.checkpoint(attempt, authorized)
        logger.atInfo {
            message = "Device token checkpoint saved"
            payload = mapOf("attemptId" to attempt.id)
        }
        return authorized
    }

    private fun signedIn(user: AppUser, accountId: Long): LoginCompletion.SignedIn =
        LoginCompletion.SignedIn(user, AppPrincipal(user.id, accountId))
}
