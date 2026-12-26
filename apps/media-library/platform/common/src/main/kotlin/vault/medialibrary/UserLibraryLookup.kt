package vault.medialibrary

import java.util.UUID

data class UserLibraryMatches(
    val byTmdbId: Map<Long, UUID> = emptyMap(),
    val byImdbId: Map<String, UUID> = emptyMap(),
) {
    fun resolve(tmdbId: Long?, imdbId: String?): UUID? = tmdbId?.let(byTmdbId::get) ?: imdbId?.let(byImdbId::get)
}

/** Narrow read-only port for cross-referencing external movie IDs against a user's Library. */
interface UserLibraryLookup {
    fun findMovies(userId: UUID, tmdbIds: Set<Long>, imdbIds: Set<String>): UserLibraryMatches
}
