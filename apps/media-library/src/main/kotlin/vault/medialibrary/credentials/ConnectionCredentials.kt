package vault.medialibrary.credentials

import vault.medialibrary.provider.realdebrid.DeviceCredentials
import vault.medialibrary.provider.realdebrid.Tokens
import java.time.Instant

// Persisted JSON field names are stable; Kotlin package names are not stored.
class ConnectionCredentials(val client: DeviceCredentials, val tokens: Tokens, val expiresAt: Instant)
