package vault.medialibrary.realdebrid

import vault.medialibrary.crypto.EncryptionContext
import vault.medialibrary.realdebrid.client.DeviceCredentials
import vault.medialibrary.realdebrid.client.RealDebridTokens
import java.time.Instant
import java.util.UUID

// Persisted JSON field names are stable; Kotlin package names are not stored.
class RealDebridCredentials(
    val client: DeviceCredentials,
    val tokens: RealDebridTokens,
    val expiresAt: Instant,
)

fun credentialContext(userId: UUID, externalAccountId: String) =
    EncryptionContext("real-debrid:account:$userId:$externalAccountId")
