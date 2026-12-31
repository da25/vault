package vault.medialibrary.simkl.account

import org.springframework.stereotype.Service
import vault.medialibrary.simkl.SimklUpstreamException
import vault.medialibrary.simkl.http.simklRequest
import java.time.Clock

@Service
class SimklAccountClient internal constructor(
    private val usersApi: SimklUsersApi,
    private val clock: Clock,
) {
    /** Fetches the authenticated Simkl user's canonical account ID and display name. */
    fun fetchUserProfile(accessToken: String): SimklUserProfile {
        val dto =
            simklRequest(clock) { usersApi.settings("Bearer $accessToken") }
                ?: throw SimklUpstreamException("Empty response from Simkl /users/settings")
        val accountId =
            dto.account.id.takeIf { it.isNotBlank() }
                ?: throw SimklUpstreamException("Simkl /users/settings did not include account.id")
        return SimklUserProfile(
            accountId = accountId,
            displayName = dto.user.name?.takeIf { it.isNotBlank() },
        )
    }
}
