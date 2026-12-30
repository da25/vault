package vault.medialibrary.integrations.media

import org.springframework.stereotype.Service
import vault.medialibrary.catalog.MovieContribution
import vault.medialibrary.catalog.identity.ExternalMovieId
import vault.medialibrary.catalog.identity.MovieIdentityConflictException
import vault.medialibrary.identification.MovieEnrichment
import vault.medialibrary.simkl.SimklProperties
import vault.medialibrary.simkl.catalog.SimklCatalogClient
import vault.medialibrary.simkl.catalog.SimklLookup
import vault.medialibrary.simkl.catalog.SimklRecommendedMovie
import vault.medialibrary.watchlist.enrichment.contribution
import vault.medialibrary.watchlist.simkl.SimklMovieUrls

@Service
class MovieLookup(
    private val settings: SimklProperties,
    private val lookup: SimklLookup,
    private val client: SimklCatalogClient,
) : MovieEnrichment {
    override fun byTmdb(id: Long): MovieContribution? = try {
        find(ExternalMovieId.Tmdb(id))
    } catch (_: RuntimeException) {
        // Supplemental artwork must never invalidate a verified TMDB match.
        null
    }

    fun find(id: ExternalMovieId): MovieContribution? {
        if (!settings.configured) {
            return null
        }
        val simklId = when (id) {
            is ExternalMovieId.Simkl -> id.id
            is ExternalMovieId.Imdb -> lookup.byImdb(id.id)
            is ExternalMovieId.Tmdb -> lookup.byTmdb(id.id)
        } ?: return null
        val movie = client.fetchMovieDetail(simklId)?.contribution() ?: return null
        if (movie.identifiers.any { it.namespace == id.namespace && it != id }) {
            throw MovieIdentityConflictException(id.namespace.code)
        }
        return MovieContribution(
            movie.source,
            movie.identifiers + id,
            movie.metadata,
            movie.simklSlug,
            movie.schemaVersion,
        )
    }

    fun movieRelated(id: Long, limit: Int): RelatedMovies {
        if (!settings.configured) {
            return RelatedMovies()
        }
        val movie = client.fetchMovieDetail(id) ?: return RelatedMovies()
        fun convert(item: SimklRecommendedMovie) = RecommendedMovie(
            item.simklId,
            item.slug,
            item.title,
            item.year,
            SimklMovieUrls.backdrop(item.fanartPath),
            SimklMovieUrls.logo(item.logoPath),
        )
        return RelatedMovies(movie.recommendations.take(limit).map(::convert), movie.similar.take(limit).map(::convert))
    }
}
