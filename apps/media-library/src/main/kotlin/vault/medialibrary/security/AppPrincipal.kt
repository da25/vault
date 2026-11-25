package vault.medialibrary.security

import java.io.Serializable
import java.security.Principal
import java.util.UUID

data class AppPrincipal(val userId: UUID, val accountId: Long) :
    Principal,
    Serializable {
    override fun getName(): String = userId.toString()

    private companion object {
        private const val serialVersionUID = 1L
    }
}
