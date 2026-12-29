package vault.medialibrary.media

import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import vault.medialibrary.CanonicalMediaStore
import vault.medialibrary.CanonicalMovieUpsert
import vault.medialibrary.CatalogEnricher
import vault.medialibrary.CatalogEnrichmentResult
import vault.medialibrary.DomainException
import vault.medialibrary.ExternalIdRef
import vault.medialibrary.MediaCatalog
import vault.medialibrary.MediaMetadataSources
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

private const val MAX_RESOLVES_PER_MINUTE = 20
private val RESOLVE_RATE_WINDOW: Duration = Duration.ofMinutes(1)
private val IMDB_ID_PATTERN = Regex("^tt\\d{1,15}$")
private val SUPPORTED_PROVIDERS =
    setOf(MediaMetadataSources.SIMKL, MediaMetadataSources.TMDB, MediaMetadataSources.IMDB)

data class MediaResolveRequest(
    val provider: String,
    val type: String = "movie",
    val externalId: String,
)

data class MediaResolveResponse(val mediaId: UUID)

class InvalidMediaResolveRequest(message: String) : DomainException(HttpStatus.BAD_REQUEST, message)

class MediaResolveRateLimited : DomainException(HttpStatus.TOO_MANY_REQUESTS, "Too many media resolve requests")

class MediaResolveUnavailable :
    DomainException(HttpStatus.SERVICE_UNAVAILABLE, "Media metadata temporarily unavailable")

@Service
class MediaResolveService(
    private val canonicalMediaStore: CanonicalMediaStore,
    private val enricher: CatalogEnricher,
    private val catalog: MediaCatalog,
) {
    private val log = LoggerFactory.getLogger(MediaResolveService::class.java)
    private val userWindows = ConcurrentHashMap<UUID, MutableList<Instant>>()

    fun lookup(provider: String, type: String, externalId: String): MediaResolveResponse {
        val parsed = validate(provider, type, externalId)
        val existingId =
            canonicalMediaStore.findMediaIdByExternalId(parsed.provider, parsed.externalId)
                ?: throw MediaNotFound()
        return MediaResolveResponse(existingId)
    }

    fun resolve(userId: UUID, request: MediaResolveRequest): MediaResolveResponse {
        val parsed = validate(request.provider, request.type, request.externalId)
        val existingId = canonicalMediaStore.findMediaIdByExternalId(parsed.provider, parsed.externalId)
        if (existingId != null) {
            return MediaResolveResponse(existingId)
        }

        enforceRateLimit(userId)

        val result =
            when (parsed.provider) {
                MediaMetadataSources.SIMKL -> enricher.enrichMovieBySimklId(parsed.externalId.toLong())
                MediaMetadataSources.TMDB -> enricher.enrichMovieByTmdbId(parsed.externalId.toLong())
                MediaMetadataSources.IMDB -> enricher.enrichMovieByImdbId(parsed.externalId)
                else -> throw InvalidMediaResolveRequest("Unsupported provider: ${parsed.provider}")
            }

        return when (result) {
            is CatalogEnrichmentResult.Enriched -> {
                val mediaId = canonicalMediaStore.upsertMovie(result.upsert)
                MediaResolveResponse(mediaId)
            }

            is CatalogEnrichmentResult.NotFound -> {
                if (parsed.provider == MediaMetadataSources.TMDB) {
                    resolveFromTmdbFallback(parsed.externalId.toLong())
                } else {
                    throw MediaNotFound()
                }
            }

            is CatalogEnrichmentResult.Unavailable -> {
                if (parsed.provider == MediaMetadataSources.TMDB) {
                    resolveFromTmdbFallback(parsed.externalId.toLong())
                } else {
                    throw MediaResolveUnavailable()
                }
            }
        }
    }

    private fun resolveFromTmdbFallback(tmdbId: Long): MediaResolveResponse {
        val metadata =
            runCatching { catalog.canonicalMovie(tmdbId) }
                .onFailure { log.warn("TMDB fallback failed for tmdbId={}", tmdbId, it) }
                .getOrElse { throw MediaResolveUnavailable() }
        val externalIds =
            buildList {
                add(ExternalIdRef(MediaMetadataSources.TMDB, metadata.tmdbId.toString()))
                metadata.imdbId?.takeIf { it.isNotBlank() }?.let {
                    add(ExternalIdRef(MediaMetadataSources.IMDB, it))
                }
            }
        val mediaId =
            canonicalMediaStore.upsertMovie(
                CanonicalMovieUpsert(
                    source = MediaMetadataSources.TMDB,
                    externalIds = externalIds,
                    title = metadata.title,
                    year = metadata.year,
                    backdropUrl = metadata.backdropUrl,
                    youtubeTrailerKey = metadata.youtubeTrailerKey,
                    authoritativeCoreFields = true,
                ),
            )
        return MediaResolveResponse(mediaId)
    }

    private fun validate(provider: String, type: String, externalId: String): ParsedResolveTarget {
        val normalizedProvider = provider.trim().lowercase()
        if (normalizedProvider !in SUPPORTED_PROVIDERS) {
            throw InvalidMediaResolveRequest("Unsupported provider: $provider")
        }
        val normalizedType = type.trim().lowercase()
        if (normalizedType != MediaType.movie.name) {
            throw InvalidMediaResolveRequest("Unsupported media type: $type")
        }
        val normalizedId = externalId.trim()
        when (normalizedProvider) {
            MediaMetadataSources.SIMKL, MediaMetadataSources.TMDB -> {
                val numeric = normalizedId.toLongOrNull()
                if (numeric == null || numeric <= 0L) {
                    throw InvalidMediaResolveRequest("External ID for $normalizedProvider must be a positive integer")
                }
                return ParsedResolveTarget(normalizedProvider, numeric.toString())
            }

            MediaMetadataSources.IMDB -> {
                if (!IMDB_ID_PATTERN.matches(normalizedId)) {
                    throw InvalidMediaResolveRequest("Invalid IMDb ID: $externalId")
                }
                return ParsedResolveTarget(normalizedProvider, normalizedId)
            }

            else -> throw InvalidMediaResolveRequest("Unsupported provider: $provider")
        }
    }

    private fun enforceRateLimit(userId: UUID) {
        val now = Instant.now()
        val cutoff = now.minus(RESOLVE_RATE_WINDOW)
        val window = userWindows.computeIfAbsent(userId) { mutableListOf() }
        synchronized(window) {
            window.removeIf { it.isBefore(cutoff) }
            if (window.size >= MAX_RESOLVES_PER_MINUTE) {
                throw MediaResolveRateLimited()
            }
            window.add(now)
        }
    }

    private data class ParsedResolveTarget(
        val provider: String,
        val externalId: String,
    )
}
