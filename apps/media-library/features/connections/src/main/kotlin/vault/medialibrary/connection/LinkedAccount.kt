package vault.medialibrary.connection

import vault.medialibrary.jooq.enums.ServiceProvider
import java.util.UUID

/** Detached authorization snapshot. Credential material must never appear in diagnostics. */
data class LinkedAccount(
    val id: UUID,
    val userId: UUID,
    val provider: ServiceProvider,
    val externalAccountId: String,
    val credentials: ByteArray,
    val authorizationGeneration: UUID,
    val reauthorizationRequired: Boolean = false,
    val refreshLeaseId: UUID? = null,
) {
    override fun toString() = "LinkedAccount(id=$id, provider=$provider)"
}
