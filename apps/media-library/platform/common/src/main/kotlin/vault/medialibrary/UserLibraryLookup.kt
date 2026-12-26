package vault.medialibrary

import java.util.UUID

/**
 * Maps external IDs (`tmdbId`, `imdbId`) to the user's owned `media.id` in Library.
 * Retained for callers that only have external IDs; canonical callers prefer [UserLibraryLookup.findOwnedMediaIds].
 */
data class UserLibraryMatches(
    val byTmdbId: Map<Long, UUID> = emptyMap(),
    val byImdbId: Map<String, UUID> = emptyMap(),
) {
    fun resolve(tmdbId: Long?, imdbId: String?): UUID? = (tmdbId?.let(byTmdbId::get)) ?: (imdbId?.let(byImdbId::get))
}

/** Provider-agnostic port for checking which canonical movies a user currently owns in their Library. */
interface UserLibraryLookup {
    fun findOwnedMediaIds(userId: UUID, mediaIds: Set<UUID>): Set<UUID>

    fun findMovies(userId: UUID, tmdbIds: Set<Long>, imdbIds: Set<String>): UserLibraryMatches
}
