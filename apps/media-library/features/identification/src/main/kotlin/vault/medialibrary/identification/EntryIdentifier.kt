package vault.medialibrary.identification

import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Service
import tools.jackson.databind.json.JsonMapper
import vault.medialibrary.connection.SourceDetailsReader
import vault.medialibrary.provider.tmdb.MediaCatalog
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
    private val toolFactory: IdentificationToolFactory = IdentificationToolFactory(mapper, catalog),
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
        val request = entry.command.scope.request
        val tools =
            toolFactory.create(
                source = {
                    sourceDetails.readDetails(
                        userId = request.userId,
                        connectionId = request.connectionId,
                        authorizationGeneration = request.authorizationGeneration,
                        sourceId = entry.sourceId,
                    )
                },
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
                checkpoint()
                repository.accept(entry, decision, canonical)
            }
        }
    }
}
