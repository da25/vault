package vault.medialibrary.identity

import java.util.UUID

data class AppUser(
    val id: UUID,
    val email: String,
    val displayName: String?,
)

/** Stable OIDC key. Email and display name can change between sign-ins. */
data class LoginIdentity(
    val issuer: String,
    val subject: String,
)
