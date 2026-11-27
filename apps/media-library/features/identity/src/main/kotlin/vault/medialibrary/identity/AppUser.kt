package vault.medialibrary.identity

import java.util.UUID

data class AppUser(
    val id: UUID,
    val email: String,
    val displayName: String?,
)
