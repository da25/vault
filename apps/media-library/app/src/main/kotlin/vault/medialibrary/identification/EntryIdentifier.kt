package vault.medialibrary.identification

import io.micrometer.core.instrument.MeterRegistry
import org.springframework.stereotype.Service
import tools.jackson.databind.json.JsonMapper
import vault.medialibrary.catalog.MetadataSource
import vault.medialibrary.catalog.MovieContribution
import vault.medialibrary.catalog.identity.ExternalMovieId
import vault.medialibrary.catalog.metadata.MovieMetadata
import vault.medialibrary.identification.evidence.SourceDetailsReader
import vault.medialibrary.identification.inference.IdentificationChat
import vault.medialibrary.identification.inference.IdentificationTools
import vault.medialibrary.identification.persistence.IdentificationRepository
import vault.medialibrary.tmdb.TmdbClient
import vault.medialibrary.tmdb.TmdbMovie
import java.time.Instant

@Service
class EntryIdentifier internal constructor(
    private val chat: IdentificationChat,
    private val configured: IdentificationPolicy,
    private val repository: IdentificationRepository,
    private val mapper: JsonMapper,
    private val tmdb: TmdbClient,
    private val enrichment: MovieEnrichment,
    private val sourceDetails: SourceDetailsReader,
    private val metrics: MeterRegistry,
) {
    fun identify(
        command: IdentificationCommand,
        attempt: Int,
        deadline: Instant,
        checkpoint: () -> Unit,
    ): IdentificationOutcome {
        require(
            command.policy.model == configured.model &&
                command.policy.promptVersion == IDENTIFICATION_PROMPT_VERSION,
        ) { "Unsupported identification policy" }
        checkpoint()
        val entry = repository.begin(command, attempt, deadline) ?: return repository.completedOutcome(command)
        repository.tryReuse(entry)?.let { return record(it, "same_owner_hash") }
        val request = entry.command.scope.request
        val tools = IdentificationTools(
            mapper,
            tmdb,
            source = { mapper.valueToTree(sourceDetails.readDetails(request.connection, entry.sourceId)) },
            checkpoint = checkpoint,
        )
        chat.run(entry, tools)
        checkpoint()
        val decision = tools.decision ?: throw IdentificationRejectedException("Model did not identify or decline")
        return when (decision) {
            is Identification.Unresolved -> {
                record(repository.unresolved(entry, decision), "model", decision.category)
            }

            is Identification.Identified -> {
                repository.acceptIfCurrent(entry, decision)?.let { return record(it, "catalog") }
                val movie = tmdb.movie(decision.tmdbId)
                checkpoint()
                val supplemental = enrichment.byTmdb(movie.tmdbId)
                checkpoint()
                val contribution = movie.contribution(command.policy.metadataVersion)
                record(repository.accept(entry, decision, contribution, supplemental), "enrichment")
            }
        }
    }

    private fun record(
        outcome: IdentificationOutcome,
        path: String,
        reason: UnresolvedReason? = null,
    ): IdentificationOutcome {
        metrics
            .counter(
                "vault.identification.decisions",
                "outcome",
                outcome.name,
                "path",
                path,
                "reason",
                reason?.name ?: "NONE",
            ).increment()
        return outcome
    }
}

fun TmdbMovie.contribution(version: Int? = null) = MovieContribution(
    source = MetadataSource.TMDB,
    identifiers = listOfNotNull(ExternalMovieId.Tmdb(tmdbId), ExternalMovieId.imdbOrNull(imdbId)),
    metadata = MovieMetadata(
        title = title,
        year = releasedDate?.year,
        releasedDate = releasedDate,
        runtimeMinutes = runtimeMinutes,
        genres = genres,
        posterUrl = posterUrl,
        backdropUrl = backdropUrl,
        youtubeTrailerKey = youtubeTrailerKey,
    ),
    schemaVersion = version,
)

fun interface MovieEnrichment {
    fun byTmdb(id: Long): MovieContribution?
}
