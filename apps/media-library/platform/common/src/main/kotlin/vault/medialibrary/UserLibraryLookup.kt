package vault.medialibrary

import java.util.UUID

/** Provider-agnostic port for checking which canonical movies a user currently owns in their Library. */
fun interface UserLibraryLookup {
    fun findOwnedMediaIds(userId: UUID, mediaIds: Set<UUID>): Set<UUID>
}
