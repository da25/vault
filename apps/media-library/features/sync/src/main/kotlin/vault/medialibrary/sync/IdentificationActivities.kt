package vault.medialibrary.sync

import io.github.oshai.kotlinlogging.KotlinLogging
import io.temporal.activity.Activity
import io.temporal.activity.ActivityInterface
import org.springframework.stereotype.Component
import vault.medialibrary.identification.EntryIdentifier
import vault.medialibrary.identification.IdentificationCommand
import vault.medialibrary.identification.IdentificationOutcome
import vault.medialibrary.identification.IdentificationRepository
import vault.medialibrary.inventory.ScanScope
import java.time.Clock
import java.util.UUID

private val logger = KotlinLogging.logger {}

@ActivityInterface
interface IdentificationOperations {
    fun select(scope: ScanScope, after: UUID?, limit: Int): List<UUID>

    fun recordFailure(command: IdentificationCommand): IdentificationOutcome

    fun identify(command: IdentificationCommand): IdentificationOutcome
}

@Component
class IdentificationActivities(
    private val repository: IdentificationRepository,
    private val identifier: EntryIdentifier,
    private val clock: Clock = Clock.systemUTC(),
) : IdentificationOperations {
    override fun select(scope: ScanScope, after: UUID?, limit: Int): List<UUID> {
        require(limit in 1..100)
        return repository.select(scope, after, limit)
    }

    override fun recordFailure(command: IdentificationCommand): IdentificationOutcome =
        repository.recordFailure(command)

    override fun identify(command: IdentificationCommand): IdentificationOutcome {
        val context = Activity.getExecutionContext()
        val info = context.info
        val deadline = info.effectiveDeadline()
        val result =
            identifier.identify(command, info.attempt, deadline) {
                context.heartbeat("identifying")
                check(clock.instant().isBefore(deadline)) { "Identification deadline exceeded" }
            }
        logger.atInfo {
            message = "Entry identification finished"
            payload = mapOf("entryId" to command.entryId, "outcome" to result, "attempt" to info.attempt)
        }
        return result
    }
}
