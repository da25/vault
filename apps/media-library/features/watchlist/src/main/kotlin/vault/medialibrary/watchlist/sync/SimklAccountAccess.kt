package vault.medialibrary.watchlist.sync

import vault.medialibrary.simkl.sync.SimklCredentials
import java.util.UUID

interface SimklAccountAccess {
    fun getValidConnection(userId: UUID, rejected: ActiveSimklConnection? = null): ActiveSimklConnection?
    fun markReauthorizationRequired(userId: UUID, active: ActiveSimklConnection)
}

class ActiveSimklConnection(
    val connectionId: UUID,
    val authorizationGeneration: UUID,
    val credentials: SimklCredentials,
    val displayName: String?,
    val canWrite: Boolean = false,
)
