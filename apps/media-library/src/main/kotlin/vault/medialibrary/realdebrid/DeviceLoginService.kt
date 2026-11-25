package vault.medialibrary.realdebrid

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
    fun start(existingAttemptId: UUID?): StartedLogin {
        val attempt = existingAttemptId?.let(attempts::find) ?: attempts.create(provider.start())
        if (attempt.userId != null) throw LoginConflict("Complete the existing login first")
        val state = codec.decode(requireNotNull(attempt.state), LoginState::class.java)
        return StartedLogin(attempt.id, DeviceInstructions(
            state.device.userCode, state.device.verificationUrl, attempt.expiresAt, attempt.interval
        ))
    }

    fun cancel(attemptId: UUID?) {
        attemptId?.let(attempts::cancel)
    }

    fun complete(attemptId: UUID?): LoginCompletion {
        val id = attemptId ?: throw LoginExpired("Start a Real-Debrid login first")
        val saved = attempts.find(id) ?: throw LoginExpired("Login expired; start again")
        saved.userId?.let { userId ->
            val user = users.find(userId) ?: throw AccessDeniedException("Local identity no longer exists")
            val accountId = attempts.accountId(userId) ?: throw AccessDeniedException("Connection no longer exists")
            access.requireAllowed(accountId)
            return signedIn(user, accountId)
        }
        val attempt = attempts.claim(id) ?: return LoginCompletion.Pending(saved.interval)
        try {
            var state = codec.decode(requireNotNull(attempt.state), LoginState::class.java)
            if (state.credentials == null) {
                val credentials = provider.credentials(state.device.deviceCode)
                    ?: return LoginCompletion.Pending(attempt.interval)
                state = LoginState(state.device, credentials)
                attempts.checkpoint(attempt, state)
            }
            if (state.tokens == null) {
                val tokens = provider.tokens(requireNotNull(state.credentials), state.device.deviceCode)
                state = LoginState(state.device, state.credentials, tokens, Instant.now().plusSeconds(tokens.expiresIn))
                attempts.checkpoint(attempt, state)
            }
            if (!requireNotNull(state.tokensExpireAt).isAfter(Instant.now())) {
                throw LoginExpired("Login token expired; cancel this attempt and start again")
            }
            val user = provider.user(requireNotNull(state.tokens).accessToken)
            access.requireAllowed(user.id)
            return signedIn(attempts.complete(attempt, user, state), user.id)
        } finally {
            attempts.release(attempt)
        }
    }

    private fun signedIn(user: AppUser, accountId: Long): LoginCompletion.SignedIn {
        return LoginCompletion.SignedIn(user, AppPrincipal(user.id, accountId))
    }
}
