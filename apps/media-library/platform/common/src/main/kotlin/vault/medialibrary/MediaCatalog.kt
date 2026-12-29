package vault.medialibrary

import tools.jackson.databind.JsonNode

data class MovieMetadata(
    val tmdbId: Long,
    val imdbId: String?,
    val title: String,
    val year: Int?,
    val backdropUrl: String?,
    val youtubeTrailerKey: String?,
) {
    init {
        require(tmdbId > 0) { "MovieMetadata tmdbId must be positive" }
        require(title.isNotBlank()) { "MovieMetadata title must be nonblank" }
    }
}

/** App-level semantic media catalog capability for searching and resolving canonical movie metadata. */
interface MediaCatalog {
    fun searchMovies(arguments: Map<String, JsonNode>): JsonNode

    fun searchTv(arguments: Map<String, JsonNode>): JsonNode

    fun searchMulti(arguments: Map<String, JsonNode>): JsonNode

    fun movieDetails(id: Long, arguments: Map<String, JsonNode> = emptyMap()): JsonNode

    fun canonicalMovie(id: Long): MovieMetadata

    fun movieCast(tmdbId: Long, limit: Int = 15): List<CastMember> = emptyList()
}
