package vault.medialibrary.identification.persistence

import org.jooq.DSLContext
import org.jooq.impl.DSL.currentOffsetDateTime
import org.jooq.impl.DSL.excluded
import org.jooq.impl.DSL.field
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import vault.medialibrary.catalog.MetadataSource
import vault.medialibrary.catalog.MovieCatalog
import vault.medialibrary.catalog.MovieContribution
import vault.medialibrary.catalog.identity.ExternalMovieId
import vault.medialibrary.identification.EntrySnapshot
import vault.medialibrary.identification.Identification
import vault.medialibrary.identification.IdentificationCommand
import vault.medialibrary.identification.IdentificationOutcome
import vault.medialibrary.identification.IdentificationWriteRejectedException
import vault.medialibrary.identification.UnresolvedReason
import vault.medialibrary.jooq.tables.records.InventoryEntryRecord
import vault.medialibrary.jooq.tables.references.ENTRY_IDENTIFICATION
import vault.medialibrary.jooq.tables.references.IDENTIFICATION_LEASE
import vault.medialibrary.jooq.tables.references.IDENTIFICATION_OBSERVATION
import vault.medialibrary.jooq.tables.references.INVENTORY_ENTRY
import vault.medialibrary.jooq.tables.references.INVENTORY_SYNC
import vault.medialibrary.jooq.tables.references.LINKED_ACCOUNT
import vault.medialibrary.persistence.databaseNow
import vault.medialibrary.persistence.databaseTimestamp
import java.time.Instant
import java.time.ZoneOffset.UTC
import java.util.UUID

internal enum class ObservationStatus { IN_PROGRESS, UNRESOLVED, FAILED }

@Repository
class IdentificationRepository(
    private val dsl: DSLContext,
    private val movieCatalog: MovieCatalog,
    private val queries: IdentificationQueries,
) {
    @Transactional
    fun begin(command: IdentificationCommand, attempt: Int, deadline: Instant): EntrySnapshot? {
        val entry = entry(command) ?: return null
        if (terminalOutcome(command) != null) {
            return null
        }
        if (!deadline.isAfter(dsl.databaseNow())) {
            throw IdentificationWriteRejectedException()
        }
        val id =
            dsl
                .insertInto(IDENTIFICATION_LEASE)
                .set(IDENTIFICATION_LEASE.ENTRY_ID, entry.id)
                .set(IDENTIFICATION_LEASE.SCAN_EPOCH, command.scope.epoch)
                .set(IDENTIFICATION_LEASE.ATTEMPT, attempt)
                .set(IDENTIFICATION_LEASE.DEADLINE, deadline.atOffset(UTC))
                .onConflict(IDENTIFICATION_LEASE.ENTRY_ID)
                .doUpdate()
                .set(IDENTIFICATION_LEASE.SCAN_EPOCH, command.scope.epoch)
                .set(IDENTIFICATION_LEASE.ATTEMPT, attempt)
                .set(IDENTIFICATION_LEASE.ID, field("uuidv7()", UUID::class.java))
                .set(IDENTIFICATION_LEASE.DEADLINE, deadline.atOffset(UTC))
                .where(
                    IDENTIFICATION_LEASE.SCAN_EPOCH.lt(command.scope.epoch).or(
                        IDENTIFICATION_LEASE.SCAN_EPOCH
                            .eq(command.scope.epoch)
                            .and(IDENTIFICATION_LEASE.ATTEMPT.le(attempt)),
                    ),
                ).returningResult(IDENTIFICATION_LEASE.ID)
                .fetchOne(IDENTIFICATION_LEASE.ID) ?: throw IdentificationWriteRejectedException()
        observe(command, ObservationStatus.IN_PROGRESS, null)
        return EntrySnapshot(
            command = command,
            sourceId = entry.sourceId!!,
            name = entry.name!!,
            hash = entry.hash!!,
            sizeBytes = entry.sizeBytes!!,
            leaseId = id,
            deadline = deadline,
        )
    }

    @Transactional
    fun acceptIfCurrent(snapshot: EntrySnapshot, result: Identification.Identified): IdentificationOutcome? =
        acceptWithMovie(snapshot, result) {
            movieCatalog.currentTmdbMovie(ExternalMovieId.Tmdb(result.tmdbId), snapshot.command.policy.metadataVersion)
        }

    @Transactional
    fun accept(
        snapshot: EntrySnapshot,
        result: Identification.Identified,
        movie: MovieContribution,
        supplemental: MovieContribution? = null,
    ): IdentificationOutcome = requireNotNull(
        acceptWithMovie(snapshot, result) {
            require(movie.source == MetadataSource.TMDB && ExternalMovieId.Tmdb(result.tmdbId) in movie.identifiers)
            if (supplemental != null) {
                require(ExternalMovieId.Tmdb(result.tmdbId) in supplemental.identifiers)
                movieCatalog.contribute(supplemental)
            }
            movieCatalog.contribute(movie)
        },
    )

    private fun acceptWithMovie(
        snapshot: EntrySnapshot,
        result: Identification.Identified,
        resolve: () -> UUID?,
    ): IdentificationOutcome? {
        if (!canPublish(snapshot)) {
            return IdentificationOutcome.SKIPPED
        }
        val mediaId = resolve() ?: return null
        return saveAcceptance(
            snapshot,
            mediaId,
            snapshot.command.policy.model,
            snapshot.command.policy.promptVersion,
            result.evidenceSummary,
            result.resolution?.label,
            reused = false,
        )
    }

    @Transactional
    fun tryReuse(snapshot: EntrySnapshot): IdentificationOutcome? {
        if (!canPublish(snapshot)) {
            return IdentificationOutcome.SKIPPED
        }
        val cached =
            queries.findAcceptedByHash(
                snapshot.command.scope.request.userId,
                snapshot.hash,
                snapshot.command.policy.identificationVersion,
            )
                ?: return null
        return saveAcceptance(
            snapshot,
            cached.mediaId,
            cached.model,
            cached.promptVersion,
            "Matched by same-owner info hash",
            null,
            reused = true,
        )
    }

    private fun saveAcceptance(
        snapshot: EntrySnapshot,
        mediaId: UUID,
        model: String,
        promptVersion: String,
        evidence: String,
        resolution: String?,
        reused: Boolean,
    ): IdentificationOutcome {
        val targetVersion = snapshot.command.policy.identificationVersion
        dsl
            .insertInto(ENTRY_IDENTIFICATION)
            .set(ENTRY_IDENTIFICATION.ENTRY_ID, snapshot.command.entryId)
            .set(ENTRY_IDENTIFICATION.MEDIA_ID, mediaId)
            .set(ENTRY_IDENTIFICATION.SCAN_EPOCH, snapshot.command.scope.epoch)
            .set(ENTRY_IDENTIFICATION.MODEL, model)
            .set(ENTRY_IDENTIFICATION.PROMPT_VERSION, promptVersion)
            .set(ENTRY_IDENTIFICATION.EVIDENCE_SUMMARY, evidence)
            .set(ENTRY_IDENTIFICATION.VIDEO_RESOLUTION, resolution)
            .set(ENTRY_IDENTIFICATION.IDENTIFICATION_VERSION, targetVersion)
            .set(ENTRY_IDENTIFICATION.REUSED, reused)
            .onConflict(ENTRY_IDENTIFICATION.ENTRY_ID)
            .doUpdate()
            .set(ENTRY_IDENTIFICATION.ACCEPTED_AT, currentOffsetDateTime())
            .set(ENTRY_IDENTIFICATION.MEDIA_ID, excluded(ENTRY_IDENTIFICATION.MEDIA_ID))
            .set(ENTRY_IDENTIFICATION.SCAN_EPOCH, excluded(ENTRY_IDENTIFICATION.SCAN_EPOCH))
            .set(ENTRY_IDENTIFICATION.MODEL, excluded(ENTRY_IDENTIFICATION.MODEL))
            .set(ENTRY_IDENTIFICATION.PROMPT_VERSION, excluded(ENTRY_IDENTIFICATION.PROMPT_VERSION))
            .set(ENTRY_IDENTIFICATION.EVIDENCE_SUMMARY, excluded(ENTRY_IDENTIFICATION.EVIDENCE_SUMMARY))
            .set(ENTRY_IDENTIFICATION.VIDEO_RESOLUTION, excluded(ENTRY_IDENTIFICATION.VIDEO_RESOLUTION))
            .set(ENTRY_IDENTIFICATION.IDENTIFICATION_VERSION, excluded(ENTRY_IDENTIFICATION.IDENTIFICATION_VERSION))
            .set(ENTRY_IDENTIFICATION.REUSED, excluded(ENTRY_IDENTIFICATION.REUSED))
            .where(ENTRY_IDENTIFICATION.IDENTIFICATION_VERSION.lt(targetVersion))
            .execute()
        dsl
            .deleteFrom(IDENTIFICATION_OBSERVATION)
            .where(IDENTIFICATION_OBSERVATION.ENTRY_ID.eq(snapshot.command.entryId))
            .execute()
        finishLease(snapshot)
        return IdentificationOutcome.IDENTIFIED
    }

    @Transactional
    fun completedOutcome(command: IdentificationCommand): IdentificationOutcome {
        entry(command) ?: return IdentificationOutcome.SKIPPED
        return terminalOutcome(command) ?: IdentificationOutcome.SKIPPED
    }

    @Transactional
    fun unresolved(snapshot: EntrySnapshot, decision: Identification.Unresolved): IdentificationOutcome {
        if (!canPublish(snapshot)) {
            return IdentificationOutcome.SKIPPED
        }
        observe(snapshot.command, ObservationStatus.UNRESOLVED, decision.reason, decision.category)
        finishLease(snapshot)
        return IdentificationOutcome.UNRESOLVED
    }

    @Transactional
    fun recordFailure(command: IdentificationCommand): IdentificationOutcome {
        entry(command) ?: return IdentificationOutcome.SKIPPED
        terminalOutcome(command)?.let { return it }
        // Never persist upstream exception messages, URLs, tokens or response bodies.
        observe(
            command,
            ObservationStatus.FAILED,
            "Identification failed after processing attempts were exhausted or rejected",
        )
        dsl.deleteFrom(IDENTIFICATION_LEASE).where(IDENTIFICATION_LEASE.ENTRY_ID.eq(command.entryId)).execute()
        return IdentificationOutcome.FAILED
    }

    private fun terminalOutcome(command: IdentificationCommand): IdentificationOutcome? {
        val existing =
            dsl
                .select(ENTRY_IDENTIFICATION.SCAN_EPOCH, ENTRY_IDENTIFICATION.IDENTIFICATION_VERSION)
                .from(ENTRY_IDENTIFICATION)
                .where(ENTRY_IDENTIFICATION.ENTRY_ID.eq(command.entryId))
                .fetchOne()
        if (existing != null) {
            val version = requireNotNull(existing[ENTRY_IDENTIFICATION.IDENTIFICATION_VERSION])
            if (version >= command.policy.identificationVersion) {
                return if (existing[ENTRY_IDENTIFICATION.SCAN_EPOCH] == command.scope.epoch) {
                    IdentificationOutcome.IDENTIFIED
                } else {
                    IdentificationOutcome.SKIPPED
                }
            }
        }
        val observation = IDENTIFICATION_OBSERVATION
        val epoch = dsl
            .select(observation.SCAN_EPOCH)
            .from(observation)
            .where(observation.ENTRY_ID.eq(command.entryId))
            .and(unresolvedAt(command.policy.identificationVersion))
            .fetchOne(observation.SCAN_EPOCH) ?: return null
        return if (epoch == command.scope.epoch) {
            IdentificationOutcome.UNRESOLVED
        } else {
            IdentificationOutcome.SKIPPED
        }
    }

    private fun canPublish(snapshot: EntrySnapshot): Boolean {
        val entry = entry(snapshot.command) ?: return false
        if (hasAcceptedIdentification(snapshot.command.entryId, snapshot.command.policy.identificationVersion)) {
            return false
        }
        val lease = IDENTIFICATION_LEASE
        val active = dsl
            .select(lease.ID)
            .from(lease)
            .where(lease.ENTRY_ID.eq(entry.id))
            .and(lease.ID.eq(snapshot.leaseId))
            .and(lease.DEADLINE.gt(databaseTimestamp()))
            .forUpdate()
            .fetchOne()
        if (active == null ||
            entry.sourceId != snapshot.sourceId || entry.name != snapshot.name || entry.hash != snapshot.hash ||
            entry.sizeBytes != snapshot.sizeBytes
        ) {
            throw IdentificationWriteRejectedException()
        }
        return true
    }

    private fun observe(
        command: IdentificationCommand,
        status: ObservationStatus,
        reason: String?,
        category: UnresolvedReason? = null,
    ) {
        val observation = IDENTIFICATION_OBSERVATION
        val fields = mapOf(
            observation.SCAN_EPOCH to command.scope.epoch,
            observation.AUTHORIZATION_GENERATION to command.scope.request.authorizationGeneration,
            observation.STATUS to status.name,
            observation.REASON to reason,
            observation.UNRESOLVED_REASON to category?.name,
            observation.IDENTIFICATION_VERSION to command.policy.identificationVersion,
            observation.MODEL to command.policy.model,
            observation.PROMPT_VERSION to command.policy.promptVersion,
            observation.OBSERVED_AT to currentOffsetDateTime(),
        )
        dsl
            .insertInto(observation)
            .set(observation.ENTRY_ID, command.entryId)
            .set(fields)
            .onConflict(observation.ENTRY_ID)
            .doUpdate()
            .set(fields)
            .execute()
    }

    // Catalog locks can outlast the lease. Rejecting here also rolls back the movie contribution.
    private fun finishLease(snapshot: EntrySnapshot) {
        val lease = IDENTIFICATION_LEASE
        val deleted = dsl
            .deleteFrom(lease)
            .where(lease.ENTRY_ID.eq(snapshot.command.entryId))
            .and(lease.ID.eq(snapshot.leaseId))
            .and(lease.DEADLINE.gt(databaseTimestamp()))
            .execute()
        if (deleted != 1) {
            throw IdentificationWriteRejectedException()
        }
    }

    private fun entry(command: IdentificationCommand): InventoryEntryRecord? {
        val request = command.scope.request
        // Keep the scan writer's lock order. Different entries can share the same grant and publication.
        dsl
            .select(LINKED_ACCOUNT.ID)
            .from(LINKED_ACCOUNT)
            .where(LINKED_ACCOUNT.ID.eq(request.connectionId))
            .and(LINKED_ACCOUNT.USER_ID.eq(request.userId))
            .and(LINKED_ACCOUNT.AUTHORIZATION_GENERATION.eq(request.authorizationGeneration))
            .forShare()
            .fetchOne() ?: throw IdentificationWriteRejectedException()
        val scan = INVENTORY_SYNC
        dsl
            .select(scan.COMPLETED_EPOCH)
            .from(scan)
            .where(scan.ACCOUNT_ID.eq(request.connectionId))
            .and(scan.SCAN_EPOCH.eq(command.scope.epoch))
            .and(scan.COMPLETED_EPOCH.eq(command.scope.epoch))
            .and(scan.SCAN_COMPLETED.isTrue)
            .and(scan.SCAN_OPEN.isFalse)
            .forShare()
            .fetchOne() ?: throw IdentificationWriteRejectedException()
        return dsl
            .selectFrom(INVENTORY_ENTRY)
            .where(
                INVENTORY_ENTRY.ID
                    .eq(command.entryId)
                    .and(INVENTORY_ENTRY.ACCOUNT_ID.eq(request.connectionId))
                    .and(INVENTORY_ENTRY.LAST_SEEN_EPOCH.eq(command.scope.epoch)),
            ).forUpdate()
            .fetchOne()
    }

    private fun hasAcceptedIdentification(entryId: UUID, identificationVersion: Int): Boolean = dsl.fetchExists(
        ENTRY_IDENTIFICATION,
        ENTRY_IDENTIFICATION.ENTRY_ID
            .eq(entryId)
            .and(ENTRY_IDENTIFICATION.IDENTIFICATION_VERSION.ge(identificationVersion)),
    )
}
