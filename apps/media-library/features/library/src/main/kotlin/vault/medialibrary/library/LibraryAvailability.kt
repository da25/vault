package vault.medialibrary.library

import java.util.UUID

/** Returns the requested movies currently available in the user's library. */
fun interface LibraryAvailability {
    fun availableMovieIds(userId: UUID, mediaIds: Set<UUID>): Set<UUID>
}
