package vault.medialibrary.catalog

import org.jooq.DSLContext
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.json.JsonMapper
import vault.medialibrary.catalog.identity.ExternalMovieId
import vault.medialibrary.catalog.identity.MovieConflictException
import vault.medialibrary.catalog.persistence.MovieIdentityRepository
import vault.medialibrary.catalog.persistence.MovieMetadataRepository
import vault.medialibrary.jooq.tables.references.MEDIA_EXTERNAL_ID
import java.util.UUID

@Repository
class MovieCatalog(
    private val dsl: DSLContext,
    mapper: JsonMapper,
) {
    private val identities = MovieIdentityRepository(dsl)
    private val metadata = MovieMetadataRepository(dsl, mapper)

    fun find(id: ExternalMovieId): UUID? = dsl
        .select(MEDIA_EXTERNAL_ID.MEDIA_ID)
        .from(MEDIA_EXTERNAL_ID)
        .where(MEDIA_EXTERNAL_ID.SOURCE.eq(id.namespace.code))
        .and(MEDIA_EXTERNAL_ID.EXTERNAL_ID.eq(id.value))
        .fetchOne(MEDIA_EXTERNAL_ID.MEDIA_ID)

    /** Call in the acceptance transaction so a concurrent merge cannot remove the selected movie. */
    @Transactional(propagation = Propagation.MANDATORY)
    fun currentTmdbMovie(id: ExternalMovieId.Tmdb, version: Int): UUID? = metadata.currentTmdbMovie(id, version)

    @Transactional
    fun contribute(movie: MovieContribution): UUID {
        val locked = identities.lock(movie.identifiers)
        val matches = if (locked.isEmpty()) {
            emptyList()
        } else {
            identities.resolve(movie.identifiers)
        }
        return save(movie, matches)
    }

    /** Lock the union once. Optional artwork cannot override or prevent an authoritative TMDB match. */
    @Transactional
    fun contributeIdentified(movie: MovieContribution, supplemental: MovieContribution?): UUID {
        require(movie.source == MetadataSource.TMDB)
        if (supplemental == null) {
            return contribute(movie)
        }
        require(supplemental.source == MetadataSource.SIMKL)
        require(movie.identifiers.any { it is ExternalMovieId.Tmdb && it in supplemental.identifiers })
        val combined = (movie.identifiers + supplemental.identifiers).distinct()
        if (combined.distinctBy { it.namespace }.size != combined.size) {
            return contribute(movie)
        }
        identities.lock(combined)
        val matches = try {
            identities.resolve(combined)
        } catch (_: MovieConflictException) {
            // Recheck the primary evidence alone. A conflict in that evidence still fails closed.
            return save(movie, identities.resolve(movie.identifiers))
        }
        val id = save(movie, matches)
        return save(supplemental, listOf(id))
    }

    /** Independent source rows. A null result means contradictory evidence, never a database failure. */
    @Transactional
    fun contributeBatch(movies: List<MovieContribution>): List<UUID?> {
        val identifiers = movies.flatMap { it.identifiers }
        val repeated = identifiers
            .groupingBy { it }
            .eachCount()
            .filterValues { it > 1 }
            .keys
        val locked = identities.lock(identifiers)
        val unchanged = metadata.unchangedListMovies(locked, movies)
        return movies.map { movie ->
            // A membership list must contain distinct movies. Neither row wins by arriving first.
            if (movie.identifiers.any { it in repeated }) {
                return@map null
            }
            if (locked.isEmpty()) {
                return@map save(movie, emptyList())
            }
            unchanged[movie]?.let { return@map it }
            val matches = try {
                identities.resolve(movie.identifiers)
            } catch (_: MovieConflictException) {
                return@map null
            }
            save(movie, matches)
        }
    }

    private fun save(movie: MovieContribution, matches: List<UUID>): UUID {
        val id = matches.firstOrNull() ?: identities.create()
        metadata.apply(id, matches, movie)
        for (duplicate in matches.drop(1)) {
            identities.merge(id, duplicate)
        }
        identities.attach(id, movie.identifiers, movie.simklSlug)
        return id
    }
}
