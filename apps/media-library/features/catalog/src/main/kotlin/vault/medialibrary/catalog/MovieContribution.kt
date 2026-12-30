package vault.medialibrary.catalog

import vault.medialibrary.catalog.identity.ExternalMovieId
import vault.medialibrary.catalog.identity.MovieIdNamespace
import vault.medialibrary.catalog.metadata.MovieMetadata

/** The list of identifiers describes one movie. The slug is a locator only. */
class MovieContribution(
    val source: MetadataSource,
    identifiers: Collection<ExternalMovieId>,
    val metadata: MovieMetadata = MovieMetadata(),
    val simklSlug: String? = null,
    val schemaVersion: Int? = null,
) {
    val identifiers = identifiers.distinct()

    init {
        require(this.identifiers.isNotEmpty()) { "A movie requires an identifier" }
        require(this.identifiers.distinctBy { it.namespace }.size == this.identifiers.size) {
            "Conflicting movie identifiers in one namespace"
        }
        require(
            simklSlug == null ||
                (source != MetadataSource.TMDB && this.identifiers.any { it.namespace == MovieIdNamespace.SIMKL }),
        )
        require(schemaVersion == null || schemaVersion > 0)
    }
}

enum class MetadataSource(val code: String) {
    TMDB("tmdb"),
    SIMKL("simkl"),
    SIMKL_LIST("simkl_list"),
}
