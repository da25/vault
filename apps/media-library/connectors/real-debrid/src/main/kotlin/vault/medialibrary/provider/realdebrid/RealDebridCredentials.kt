package vault.medialibrary.provider.realdebrid

import java.time.Instant

// Persisted JSON field names are stable; Kotlin package names are not stored.
class RealDebridCredentials(
    val client: DeviceCredentials,
    val tokens: RealDebridTokens,
    val expiresAt: Instant,
)
