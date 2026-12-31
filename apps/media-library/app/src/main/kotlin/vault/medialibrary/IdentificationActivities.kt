package vault.medialibrary

import io.github.oshai.kotlinlogging.KotlinLogging
import io.temporal.activity.Activity
import io.temporal.activity.ActivityInterface
import org.springframework.stereotype.Component
import java.time.Clock
import java.util.UUID

private val logger = KotlinLogging.logger {}

@ActivityInterface
interface IdentificationActivities {
    fun select(scope: ScanScope, after: UUID?, limit: Int, identificationVersion: Int): List<UUID>

    fun recordFailure(command: IdentificationCommand): IdentificationOutcome

    fun identify(command: IdentificationCommand): IdentificationOutcome
}

@Component("identificationActivities")
internal class IdentificationActivitiesImpl(
    private val repository: IdentificationRepository,
    private val queries: IdentificationQueries,
    private val identifier: EntryIdentifier,
    private val clock: Clock,
) : IdentificationActivities {
    override fun select(scope: ScanScope, after: UUID?, limit: Int, identificationVersion: Int): List<UUID> {
        require(limit in 1..100)
        return queries.select(scope, after, limit, identificationVersion)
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
