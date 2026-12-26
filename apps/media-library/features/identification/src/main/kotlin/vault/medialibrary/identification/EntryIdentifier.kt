package vault.medialibrary.identification

import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import tools.jackson.databind.json.JsonMapper
import vault.medialibrary.CatalogEnricher
import vault.medialibrary.CatalogEnrichmentResult
import vault.medialibrary.MediaCatalog
import vault.medialibrary.connection.SourceDetailsReader
import java.time.Instant

private val logger = KotlinLogging.logger {}

@Service
class EntryIdentifier internal constructor(
    private val chat: IdentificationChat,
    private val configured: IdentificationPolicy,
    private val repository: IdentificationRepository,
    private val mapper: JsonMapper,
    private val catalog: MediaCatalog,
    private val sourceDetails: SourceDetailsReader,
    private val enricher: CatalogEnricher? = null,
    private val toolFactory: IdentificationToolFactory = IdentificationToolFactory(mapper, catalog),
) {
    @Autowired
    constructor(
        chat: IdentificationChat,
        configured: IdentificationPolicy,
        repository: IdentificationRepository,
        mapper: JsonMapper,
        catalog: MediaCatalog,
        sourceDetails: SourceDetailsReader,
        enricher: CatalogEnricher,
    ) : this(
        chat = chat,
        configured = configured,
        repository = repository,
        mapper = mapper,
        catalog = catalog,
        sourceDetails = sourceDetails,
        enricher = enricher,
        toolFactory = IdentificationToolFactory(mapper, catalog),
    )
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
        IdentificationPreFilter.refusalReason(entry.name)?.let { reason ->
            logger.atInfo {
                message = "Entry refused by deterministic pre-filter"
                payload =
                    mapOf(
                        "entryId" to command.entryId,
                        "reason" to reason,
                    )
            }
            return repository.unresolved(entry, reason)
        }
        repository.findAcceptedByHash(entry.hash, command.policy.identificationVersion)?.let { cached ->
            logger.atInfo {
                message = "Entry identified via info-hash consensus cache"
                payload =
                    mapOf(
                        "entryId" to command.entryId,
                        "mediaId" to cached.mediaId,
                    )
            }
            return repository.acceptCached(entry, cached)
        }
        val request = entry.command.scope.request
        val tools =
            toolFactory.create(
                source = { sourceDetails.readDetails(request.connection, entry.sourceId) },
                checkpoint = checkpoint,
            )
        chat.run(entry, tools)
        checkpoint()
        val decision = tools.decision ?: throw IdentificationRejected("Model did not identify or decline")
        return when (decision) {
            is Identification.Unresolved -> {
                logger.atInfo {
                    message = "Entry left unresolved"
                    payload =
                        mapOf(
                            "entryId" to command.entryId,
                            "reason" to decision.reason,
                            "model" to command.policy.model,
                            "promptVersion" to command.policy.promptVersion,
                        )
                }
                repository.unresolved(entry, decision.reason)
            }

            is Identification.Identified -> {
                val canonical = catalog.canonicalMovie(decision.tmdbId)
                val enrichment =
                    (enricher?.enrichMovieByTmdbId(decision.tmdbId) as? CatalogEnrichmentResult.Enriched)?.upsert
                checkpoint()
                repository.accept(entry, decision, canonical, enrichment)
            }
        }
    }
}
