package vault.medialibrary.realdebrid

import org.slf4j.LoggerFactory
import org.springframework.security.access.AccessDeniedException
import org.springframework.stereotype.Service
import vault.medialibrary.identity.AppUser
import vault.medialibrary.identity.UserRepository
import vault.medialibrary.security.AccountAccessPolicy
import vault.medialibrary.security.AppPrincipal
import java.net.URI
import java.time.Instant
import java.util.UUID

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
    private val access: AccountAccessPolicy
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun start(existingAttemptId: UUID?): StartedLogin {
        val attempt = existingAttemptId?.let(attempts::find) ?: attempts.create(provider.start())
        if (attempt.userId != null) throw LoginConflict("Complete the existing login first")
        val state = codec.loginState(requireNotNull(attempt.state))
        log.atInfo().addKeyValue("attemptId", attempt.id).log("Device login instructions ready")
        return StartedLogin(attempt.id, DeviceInstructions(
            state.device.userCode, state.device.verificationUrl, attempt.expiresAt, attempt.interval
        ))
    }

    fun cancel(attemptId: UUID?) {
        attemptId?.let {
            attempts.cancel(it)
            log.atInfo().addKeyValue("attemptId", it).log("Pending device login canceled")
        }
    }

    fun complete(attemptId: UUID?): LoginCompletion {
        val id = attemptId ?: throw LoginExpired("Start a Real-Debrid login first")
        val saved = attempts.find(id) ?: throw LoginExpired("Login expired; start again")
        saved.userId?.let { userId ->
            val user = users.find(userId) ?: throw AccessDeniedException("Local identity no longer exists")
            val accountId = attempts.accountId(userId) ?: throw AccessDeniedException("Connection no longer exists")
            access.requireAllowed(accountId)
            log.atDebug().addKeyValue("attemptId", id).log("Device login completion receipt reused")
            return signedIn(user, accountId)
        }
        val attempt = attempts.claim(id) ?: run {
            log.atDebug().addKeyValue("attemptId", id).addKeyValue("retryAfter", saved.interval).log("Device login poll deferred")
            return LoginCompletion.Pending(saved.interval)
        }
        log.atDebug().addKeyValue("attemptId", id).log("Device login poll claimed")
        try {
            val started = System.nanoTime()
            val state = codec.loginState(requireNotNull(attempt.state))
            val authorized = when (state) {
                is Authorized -> state
                is Approved -> authorize(attempt, state)
                is AwaitingApproval -> {
                    val credentials = provider.credentials(state.device.deviceCode)
                        ?: return LoginCompletion.Pending(attempt.interval)
                    val approved = Approved(state.device, credentials)
                    attempts.checkpoint(attempt, approved)
                    log.atInfo().addKeyValue("attemptId", id).log("Device approval checkpoint saved")
                    authorize(attempt, approved)
                }
            }
            if (!authorized.tokensExpireAt.isAfter(Instant.now())) {
                throw LoginExpired("Login token expired; cancel this attempt and start again")
            }
            val user = provider.user(authorized.tokens.accessToken)
            access.requireAllowed(user.id)
            val result = signedIn(attempts.complete(attempt, user, authorized), user.id)
            log.atInfo().addKeyValue("attemptId", id)
                .addKeyValue("durationMs", (System.nanoTime() - started) / 1_000_000)
                .log("Device login committed")
            return result
        } catch (error: Exception) {
            // Exception text/cause can contain provider URLs, credentials or personal profile data.
            log.atWarn().addKeyValue("attemptId", id).addKeyValue("failureType", error.javaClass.simpleName)
                .log("Device login attempt failed")
            throw error
        } finally {
            attempts.release(attempt)
        }
    }

    private fun authorize(attempt: LoginAttempt, state: Approved): Authorized {
        val tokens = provider.tokens(state.credentials, state.device.deviceCode)
        val authorized = Authorized(state.device, state.credentials, tokens, Instant.now().plusSeconds(tokens.expiresIn))
        attempts.checkpoint(attempt, authorized)
        log.atInfo().addKeyValue("attemptId", attempt.id).log("Device token checkpoint saved")
        return authorized
    }

    private fun signedIn(user: AppUser, accountId: Long): LoginCompletion.SignedIn {
        return LoginCompletion.SignedIn(user, AppPrincipal(user.id, accountId))
    }
}
