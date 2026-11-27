package vault.medialibrary.identification

import org.jooq.DSLContext
import org.jooq.impl.DSL.currentOffsetDateTime
import org.jooq.impl.DSL.field
import org.jooq.impl.DSL.trueCondition
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import vault.medialibrary.inventory.ScanScope
import vault.medialibrary.jooq.tables.records.DebridEntryRecord
import vault.medialibrary.jooq.tables.references.DEBRID_CONNECTION
import vault.medialibrary.jooq.tables.references.DEBRID_ENTRY
import vault.medialibrary.jooq.tables.references.ENTRY_IDENTIFICATION
import vault.medialibrary.jooq.tables.references.IDENTIFICATION_LEASE
import vault.medialibrary.jooq.tables.references.IDENTIFICATION_OBSERVATION
import vault.medialibrary.jooq.tables.references.MEDIA
import vault.medialibrary.jooq.tables.references.SERVICE_CONNECTION
import vault.medialibrary.persistence.databaseNow
import vault.medialibrary.provider.tmdb.MovieMetadata
import java.time.Instant
import java.time.ZoneOffset.UTC
import java.util.UUID

@Repository
class IdentificationRepository(private val dsl: DSLContext) {
    fun select(scope: ScanScope, after: UUID?, limit: Int): List<UUID> = dsl
        .select(DEBRID_ENTRY.ID)
        .from(DEBRID_ENTRY)
        .join(SERVICE_CONNECTION)
        .on(SERVICE_CONNECTION.ID.eq(DEBRID_ENTRY.CONNECTION_ID))
        .where(
            SERVICE_CONNECTION.USER_ID
                .eq(scope.request.userId)
                .and(DEBRID_ENTRY.CONNECTION_ID.eq(scope.request.connectionId))
                .and(
                    if (after == null) {
                        trueCondition()
                    } else {
                        DEBRID_ENTRY.ID.gt(after)
                    },
                ).andNotExists(
                    dsl
                        .selectOne()
                        .from(ENTRY_IDENTIFICATION)
                        .where(ENTRY_IDENTIFICATION.ENTRY_ID.eq(DEBRID_ENTRY.ID)),
                ),
        ).orderBy(DEBRID_ENTRY.ID)
        .limit(limit)
        .fetch(DEBRID_ENTRY.ID)
        .filterNotNull()

    @Transactional
    fun begin(command: IdentificationCommand, attempt: Int, deadline: Instant): EntrySnapshot? {
        val entry = entry(command) ?: return null
        if (terminalOutcome(command) != null) {
            return null
        }
        if (!deadline.isAfter(dsl.databaseNow())) {
            throw IdentificationWriteRejected()
        }
        val previous =
            dsl
                .selectFrom(
                    IDENTIFICATION_LEASE,
                ).where(IDENTIFICATION_LEASE.ENTRY_ID.eq(entry.id))
                .forUpdate()
                .fetchOne()
        if (previous != null && (
                previous.scanEpoch!! > command.scope.epoch ||
                    (previous.scanEpoch == command.scope.epoch && previous.attempt!! > attempt)
                )
        ) {
            throw IdentificationWriteRejected()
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
                .returningResult(IDENTIFICATION_LEASE.ID)
                .fetchSingle(IDENTIFICATION_LEASE.ID)!!
        observe(command, IdentificationStatus.IN_PROGRESS, null)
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
    fun accept(
        snapshot: EntrySnapshot,
        result: Identification.Identified,
        media: MovieMetadata,
    ): IdentificationOutcome {
        val entry = entry(snapshot.command) ?: return IdentificationOutcome.SKIPPED
        if (accepted(entry.id!!)) {
            return IdentificationOutcome.SKIPPED
        }
        verifyLease(snapshot, entry)
        require(result.tmdbId == media.tmdbId)
        val mediaId =
            dsl
                .insertInto(MEDIA)
                .set(MEDIA.TYPE, "movie")
                .set(MEDIA.TMDB_ID, media.tmdbId)
                .set(MEDIA.IMDB_ID, media.imdbId)
                .set(MEDIA.TITLE, media.title)
                .set(MEDIA.YEAR, media.year)
                .set(MEDIA.BACKDROP_URL, media.backdropUrl)
                .set(MEDIA.YOUTUBE_TRAILER_KEY, media.youtubeTrailerKey)
                .onConflict(MEDIA.TYPE, MEDIA.TMDB_ID)
                .doUpdate()
                .set(MEDIA.IMDB_ID, media.imdbId)
                .set(MEDIA.TITLE, media.title)
                .set(MEDIA.YEAR, media.year)
                .set(MEDIA.BACKDROP_URL, media.backdropUrl)
                .set(MEDIA.YOUTUBE_TRAILER_KEY, media.youtubeTrailerKey)
                .returningResult(MEDIA.ID)
                .fetchSingle(MEDIA.ID)!!
        dsl
            .insertInto(ENTRY_IDENTIFICATION)
            .set(ENTRY_IDENTIFICATION.ENTRY_ID, entry.id)
            .set(ENTRY_IDENTIFICATION.MEDIA_ID, mediaId)
            .set(ENTRY_IDENTIFICATION.SCAN_EPOCH, snapshot.command.scope.epoch)
            .set(ENTRY_IDENTIFICATION.MODEL, snapshot.command.policy.model)
            .set(ENTRY_IDENTIFICATION.PROMPT_VERSION, snapshot.command.policy.promptVersion)
            .set(ENTRY_IDENTIFICATION.EVIDENCE_SUMMARY, result.evidenceSummary)
            .set(ENTRY_IDENTIFICATION.VIDEO_RESOLUTION, result.resolution)
            .execute()
        dsl
            .deleteFrom(IDENTIFICATION_OBSERVATION)
            .where(IDENTIFICATION_OBSERVATION.ENTRY_ID.eq(entry.id))
            .execute()
        releaseLease(snapshot.command.entryId)
        return IdentificationOutcome.IDENTIFIED
    }

    @Transactional
    fun completedOutcome(command: IdentificationCommand): IdentificationOutcome {
        entry(command) ?: return IdentificationOutcome.SKIPPED
        return terminalOutcome(command) ?: IdentificationOutcome.SKIPPED
    }

    @Transactional
    fun unresolved(snapshot: EntrySnapshot, reason: String): IdentificationOutcome {
        val entry = entry(snapshot.command) ?: return IdentificationOutcome.SKIPPED
        if (accepted(entry.id!!)) {
            return IdentificationOutcome.SKIPPED
        }
        verifyLease(snapshot, entry)
        require(reason.isNotBlank())
        observe(snapshot.command, IdentificationStatus.UNRESOLVED, reason)
        releaseLease(snapshot.command.entryId)
        return IdentificationOutcome.UNRESOLVED
    }

    @Transactional
    fun recordFailure(command: IdentificationCommand): IdentificationOutcome {
        entry(command) ?: return IdentificationOutcome.SKIPPED
        terminalOutcome(command)?.let { return it }
        // Never persist upstream exception messages, URLs, tokens or response bodies.
        observe(
            command,
            IdentificationStatus.FAILED,
            "Identification failed after processing attempts were exhausted or rejected",
        )
        releaseLease(command.entryId)
        return IdentificationOutcome.FAILED
    }

    private fun terminalOutcome(command: IdentificationCommand): IdentificationOutcome? {
        val acceptedEpoch =
            dsl
                .select(ENTRY_IDENTIFICATION.SCAN_EPOCH)
                .from(ENTRY_IDENTIFICATION)
                .where(ENTRY_IDENTIFICATION.ENTRY_ID.eq(command.entryId))
                .fetchOne(ENTRY_IDENTIFICATION.SCAN_EPOCH)
        if (acceptedEpoch != null) {
            return if (acceptedEpoch ==
                command.scope.epoch
            ) {
                IdentificationOutcome.IDENTIFIED
            } else {
                IdentificationOutcome.SKIPPED
            }
        }
        val unresolved =
            dsl.fetchExists(
                IDENTIFICATION_OBSERVATION,
                IDENTIFICATION_OBSERVATION.ENTRY_ID
                    .eq(command.entryId)
                    .and(IDENTIFICATION_OBSERVATION.SCAN_EPOCH.eq(command.scope.epoch))
                    .and(
                        IDENTIFICATION_OBSERVATION.AUTHORIZATION_GENERATION.eq(
                            command.scope.request.authorizationGeneration,
                        ),
                    ).and(IDENTIFICATION_OBSERVATION.STATUS.eq(IdentificationStatus.UNRESOLVED.name)),
            )
        return if (unresolved) {
            IdentificationOutcome.UNRESOLVED
        } else {
            null
        }
    }

    private fun verifyLease(snapshot: EntrySnapshot, entry: DebridEntryRecord) {
        val lease =
            dsl
                .selectFrom(IDENTIFICATION_LEASE)
                .where(IDENTIFICATION_LEASE.ENTRY_ID.eq(entry.id))
                .forUpdate()
                .fetchOne()
                ?: throw IdentificationWriteRejected()
        if (lease.id != snapshot.leaseId ||
            !lease.deadline!!
                .toInstant()
                .isAfter(dsl.databaseNow()) ||
            entry.sourceId != snapshot.sourceId || entry.name != snapshot.name || entry.hash != snapshot.hash ||
            entry.sizeBytes != snapshot.sizeBytes
        ) {
            throw IdentificationWriteRejected()
        }
    }

    private fun observe(command: IdentificationCommand, status: IdentificationStatus, reason: String?) {
        dsl
            .insertInto(IDENTIFICATION_OBSERVATION)
            .set(IDENTIFICATION_OBSERVATION.ENTRY_ID, command.entryId)
            .set(IDENTIFICATION_OBSERVATION.SCAN_EPOCH, command.scope.epoch)
            .set(IDENTIFICATION_OBSERVATION.AUTHORIZATION_GENERATION, command.scope.request.authorizationGeneration)
            .set(IDENTIFICATION_OBSERVATION.STATUS, status.name)
            .set(IDENTIFICATION_OBSERVATION.REASON, reason)
            .set(IDENTIFICATION_OBSERVATION.MODEL, command.policy.model)
            .set(IDENTIFICATION_OBSERVATION.PROMPT_VERSION, command.policy.promptVersion)
            .onConflict(IDENTIFICATION_OBSERVATION.ENTRY_ID)
            .doUpdate()
            .set(IDENTIFICATION_OBSERVATION.SCAN_EPOCH, command.scope.epoch)
            .set(IDENTIFICATION_OBSERVATION.AUTHORIZATION_GENERATION, command.scope.request.authorizationGeneration)
            .set(IDENTIFICATION_OBSERVATION.STATUS, status.name)
            .set(IDENTIFICATION_OBSERVATION.REASON, reason)
            .set(IDENTIFICATION_OBSERVATION.MODEL, command.policy.model)
            .set(IDENTIFICATION_OBSERVATION.PROMPT_VERSION, command.policy.promptVersion)
            .set(
                IDENTIFICATION_OBSERVATION.OBSERVED_AT,
                currentOffsetDateTime(),
            ).execute()
    }

    private fun releaseLease(entryId: UUID) {
        dsl
            .deleteFrom(IDENTIFICATION_LEASE)
            .where(IDENTIFICATION_LEASE.ENTRY_ID.eq(entryId))
            .execute()
    }

    private fun entry(command: IdentificationCommand): DebridEntryRecord? {
        val request = command.scope.request
        val parent =
            dsl
                .selectFrom(SERVICE_CONNECTION)
                .where(
                    SERVICE_CONNECTION.ID
                        .eq(request.connectionId)
                        .and(SERVICE_CONNECTION.USER_ID.eq(request.userId)),
                ).forUpdate()
                .fetchOne() ?: throw IdentificationWriteRejected()
        if (parent.authorizationGeneration != request.authorizationGeneration) {
            throw IdentificationWriteRejected()
        }
        val scan =
            dsl
                .selectFrom(DEBRID_CONNECTION)
                .where(DEBRID_CONNECTION.ID.eq(parent.id))
                .forUpdate()
                .fetchOne()
                ?: throw IdentificationWriteRejected()
        if (scan.scanEpoch != command.scope.epoch || scan.scanCompleted != true ||
            scan.scanOpen != false
        ) {
            throw IdentificationWriteRejected()
        }
        return dsl
            .selectFrom(DEBRID_ENTRY)
            .where(
                DEBRID_ENTRY.ID
                    .eq(command.entryId)
                    .and(DEBRID_ENTRY.CONNECTION_ID.eq(parent.id)),
            ).forUpdate()
            .fetchOne()
    }

    private fun accepted(entryId: UUID): Boolean =
        dsl.fetchExists(ENTRY_IDENTIFICATION, ENTRY_IDENTIFICATION.ENTRY_ID.eq(entryId))
}
