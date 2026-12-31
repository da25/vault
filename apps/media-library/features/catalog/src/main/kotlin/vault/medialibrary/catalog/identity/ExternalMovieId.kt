package vault.medialibrary.catalog.identity

enum class MovieIdNamespace(val code: String) {
    TMDB("tmdb"),
    IMDB("imdb"),
    SIMKL("simkl"),
}

/** Only movie IDs belong here. TMDB series IDs have a different namespace. */
sealed class ExternalMovieId(
    val namespace: MovieIdNamespace,
    val value: String,
) {
    data class Tmdb(val id: Long) : ExternalMovieId(MovieIdNamespace.TMDB, id.toString()) {
        init {
            require(id > 0)
        }
    }

    data class Simkl(val id: Long) : ExternalMovieId(MovieIdNamespace.SIMKL, id.toString()) {
        init {
            require(id > 0)
        }
    }

    data class Imdb(val id: String) : ExternalMovieId(MovieIdNamespace.IMDB, id) {
        init {
            require(IMDB_TITLE.matches(id))
        }
    }

    companion object {
        private val IMDB_TITLE = Regex("tt[0-9]+")

        // Missing or malformed optional cross-references are never evidence for a merge.
        fun imdbOrNull(raw: String?): Imdb? = raw?.trim()?.takeIf(IMDB_TITLE::matches)?.let(::Imdb)
    }
}

sealed class MovieConflictException(message: String) : RuntimeException(message)

class MovieIdentityConflictException(namespace: String) :
    MovieConflictException("Conflicting $namespace movie identifiers")

class MovieWatchConflictException : MovieConflictException("Conflicting watch histories for the same account")
