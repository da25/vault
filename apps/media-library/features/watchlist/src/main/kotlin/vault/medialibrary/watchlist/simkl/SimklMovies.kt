package vault.medialibrary.watchlist.simkl

import vault.medialibrary.catalog.identity.ExternalMovieId

internal fun simklMovieIdentifiers(simklId: Long, tmdbId: Long?, imdbId: String?): List<ExternalMovieId> = buildList {
    add(ExternalMovieId.Simkl(simklId))
    tmdbId?.let { add(ExternalMovieId.Tmdb(it)) }
    ExternalMovieId.imdbOrNull(imdbId)?.let(::add)
}

internal const val SIMKL_METADATA_SCHEMA_VERSION = 1

object SimklMovieUrls {
    fun poster(path: String?) = image("posters", path, "w.webp")
    fun backdrop(path: String?) = image("fanart", path, "mobile.webp")
    fun logo(path: String?) = image("logos", path, "w.avif")

    private fun image(kind: String, path: String?, suffix: String): String? =
        path?.takeIf { it.isNotBlank() }?.let { "https://simkl.in/$kind/${it}_$suffix" }
}
