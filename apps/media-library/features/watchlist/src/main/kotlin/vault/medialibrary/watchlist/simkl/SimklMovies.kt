package vault.medialibrary.watchlist.simkl

import vault.medialibrary.catalog.identity.ExternalMovieId
import java.net.URI

internal fun simklMovieIdentifiers(simklId: Long, tmdbId: Long?, imdbId: String?): List<ExternalMovieId> = buildList {
    add(ExternalMovieId.Simkl(simklId))
    tmdbId?.let { add(ExternalMovieId.Tmdb(it)) }
    ExternalMovieId.imdbOrNull(imdbId)?.let(::add)
}

internal const val SIMKL_METADATA_SCHEMA_VERSION = 1

object SimklMovieUrls {
    fun movie(id: Long, slug: String?): URI {
        val base = URI.create("https://simkl.com/movies/$id/")
        if (slug.isNullOrBlank() || slug == "." || slug == ".." || slug.any { it in "/?#%:" }) {
            return base
        }
        return runCatching { base.resolve(slug) }.getOrDefault(base)
    }

    fun poster(path: String?) = image("posters", path, "w.webp")
    fun backdrop(path: String?) = image("fanart", path, "mobile.webp")
    fun logo(path: String?) = image("logos", path, "w.avif")

    private fun image(kind: String, path: String?, suffix: String): String? =
        path?.takeIf { it.isNotBlank() }?.let { "https://simkl.in/$kind/${it}_$suffix" }
}
