package vault.medialibrary.integrations.media

import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException
import vault.medialibrary.catalog.MovieCatalog
import vault.medialibrary.catalog.identity.ExternalMovieId
import vault.medialibrary.identification.contribution
import vault.medialibrary.library.LibraryMovieNotFoundException
import vault.medialibrary.tmdb.TmdbClient
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

private const val MAX_RESOLVES_PER_MINUTE = 20
private val RESOLVE_RATE_WINDOW: Duration = Duration.ofMinutes(1)
data class MediaResolveRequest(
    val provider: String,
    val type: String = "movie",
    val externalId: String,
)

data class MediaResolveResponse(val mediaId: UUID)

@Service
class MediaResolveService(
    private val catalog: MovieCatalog,
    private val lookup: MovieLookup,
    private val tmdb: TmdbClient,
) {
    private val userWindows = ConcurrentHashMap<UUID, MutableList<Instant>>()

    fun resolve(userId: UUID, request: MediaResolveRequest): MediaResolveResponse {
        val value = request.externalId.trim()
        val number = value.toLongOrNull()?.takeIf { it > 0 }
        val id = when (request.provider.trim().lowercase()) {
            "tmdb" -> number?.let { ExternalMovieId.Tmdb(it) }
            "simkl" -> number?.let { ExternalMovieId.Simkl(it) }
            "imdb" -> ExternalMovieId.imdbOrNull(value.takeIf { it.length <= 17 })
            else -> null
        }
        if (id == null || !request.type.trim().equals("movie", ignoreCase = true)) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid movie identifier")
        }
        catalog.find(id)?.let { return MediaResolveResponse(it) }
        enforceRateLimit(userId)
        val movie = when (id) {
            is ExternalMovieId.Tmdb -> lookup.byTmdb(id.id) ?: tmdb.movie(id.id).contribution()
            else -> lookup.find(id) ?: throw LibraryMovieNotFoundException()
        }
        return MediaResolveResponse(catalog.contribute(movie))
    }

    private fun enforceRateLimit(userId: UUID) {
        val now = Instant.now()
        val cutoff = now.minus(RESOLVE_RATE_WINDOW)
        val window = userWindows.computeIfAbsent(userId) { mutableListOf() }
        synchronized(window) {
            window.removeIf { it.isBefore(cutoff) }
            if (window.size >= MAX_RESOLVES_PER_MINUTE) {
                throw ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many media resolve requests")
            }
            window.add(now)
        }
    }
}
