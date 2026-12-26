package vault.medialibrary.identification

import org.jooq.DSLContext
import org.jooq.impl.DSL.currentOffsetDateTime
import org.jooq.impl.DSL.field
import org.jooq.impl.DSL.lower
import org.jooq.impl.DSL.trueCondition
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import vault.medialibrary.IdentificationStatus
import vault.medialibrary.MovieMetadata
import vault.medialibrary.inventory.ScanScope
import vault.medialibrary.jooq.tables.records.InventoryEntryRecord
import vault.medialibrary.jooq.tables.references.ENTRY_IDENTIFICATION
import vault.medialibrary.jooq.tables.references.IDENTIFICATION_LEASE
import vault.medialibrary.jooq.tables.references.IDENTIFICATION_OBSERVATION
import vault.medialibrary.jooq.tables.references.INVENTORY_ENTRY
import vault.medialibrary.jooq.tables.references.INVENTORY_SYNC
import vault.medialibrary.jooq.tables.references.LINKED_ACCOUNT
import vault.medialibrary.jooq.tables.references.MEDIA
import vault.medialibrary.persistence.databaseNow
import java.time.Instant
import java.time.ZoneOffset.UTC
import java.util.UUID

data class CachedHashIdentification(
    val mediaId: UUID,
    val resolution: String?,
)

private val INFO_HASH_PATTERN = Regex("^[a-f0-9]{40}$")
private val DEGENERATE_HASHES =
    setOf(
        "da39a3ee5e6b4b0d3255bfef95601890afd80709", // sha1("")
        "0".repeat(40),
    )

@Repository
class IdentificationRepository(private val dsl: DSLContext) {
    fun select(scope: ScanScope, after: UUID?, limit: Int, identificationVersion: Int = 1): List<UUID> = dsl
        .select(INVENTORY_ENTRY.ID)
        .from(INVENTORY_ENTRY)
        .join(INVENTORY_SYNC)
        .on(INVENTORY_SYNC.ACCOUNT_ID.eq(INVENTORY_ENTRY.ACCOUNT_ID))
        .join(LINKED_ACCOUNT)
        .on(LINKED_ACCOUNT.ID.eq(INVENTORY_ENTRY.ACCOUNT_ID))
        .where(
            LINKED_ACCOUNT.USER_ID
                .eq(scope.request.userId)
                .and(INVENTORY_ENTRY.ACCOUNT_ID.eq(scope.request.connectionId))
                .and(INVENTORY_ENTRY.LAST_SEEN_EPOCH.ge(INVENTORY_SYNC.COMPLETED_EPOCH))
                .and(
                    if (after == null) {
                        trueCondition()
                    } else {
                        INVENTORY_ENTRY.ID.gt(after)
                    },
                ).andNotExists(
                    dsl
                        .selectOne()
                        .from(ENTRY_IDENTIFICATION)
                        .where(
                            ENTRY_IDENTIFICATION.ENTRY_ID
                                .eq(INVENTORY_ENTRY.ID)
                                .and(ENTRY_IDENTIFICATION.IDENTIFICATION_VERSION.ge(identificationVersion)),
                        ),
                ),
        ).orderBy(INVENTORY_ENTRY.ID)
        .limit(limit)
        .fetch(INVENTORY_ENTRY.ID)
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
        val targetVersion = snapshot.command.policy.identificationVersion
        if (accepted(entry.id!!, targetVersion)) {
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
                .set(MEDIA.METADATA_VERSION, snapshot.command.policy.metadataVersion)
                .onConflict(MEDIA.TYPE, MEDIA.TMDB_ID)
                .doUpdate()
                .set(MEDIA.IMDB_ID, media.imdbId)
                .set(MEDIA.TITLE, media.title)
                .set(MEDIA.YEAR, media.year)
                .set(MEDIA.BACKDROP_URL, media.backdropUrl)
                .set(MEDIA.YOUTUBE_TRAILER_KEY, media.youtubeTrailerKey)
                .set(MEDIA.METADATA_VERSION, snapshot.command.policy.metadataVersion)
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
            .set(ENTRY_IDENTIFICATION.IDENTIFICATION_VERSION, targetVersion)
            .onConflict(ENTRY_IDENTIFICATION.ENTRY_ID)
            .doUpdate()
            .set(ENTRY_IDENTIFICATION.MEDIA_ID, mediaId)
            .set(ENTRY_IDENTIFICATION.SCAN_EPOCH, snapshot.command.scope.epoch)
            .set(ENTRY_IDENTIFICATION.MODEL, snapshot.command.policy.model)
            .set(ENTRY_IDENTIFICATION.PROMPT_VERSION, snapshot.command.policy.promptVersion)
            .set(ENTRY_IDENTIFICATION.EVIDENCE_SUMMARY, result.evidenceSummary)
            .set(ENTRY_IDENTIFICATION.VIDEO_RESOLUTION, result.resolution)
            .set(ENTRY_IDENTIFICATION.IDENTIFICATION_VERSION, targetVersion)
            .where(ENTRY_IDENTIFICATION.IDENTIFICATION_VERSION.lt(targetVersion))
            .execute()
        dsl
            .deleteFrom(IDENTIFICATION_OBSERVATION)
            .where(IDENTIFICATION_OBSERVATION.ENTRY_ID.eq(entry.id))
            .execute()
        releaseLease(snapshot.command.entryId)
        return IdentificationOutcome.IDENTIFIED
    }

    /**
     * Looks up an existing accepted movie identification for the same 40-char torrent info-hash
     * at or above [minIdentificationVersion], avoiding redundant LLM and TMDB calls.
     */
    fun findAcceptedByHash(hash: String, minIdentificationVersion: Int): CachedHashIdentification? {
        val normalized = hash.trim().lowercase()
        if (!INFO_HASH_PATTERN.matches(normalized) || normalized in DEGENERATE_HASHES) {
            return null
        }
        return dsl
            .select(
                ENTRY_IDENTIFICATION.MEDIA_ID,
                ENTRY_IDENTIFICATION.VIDEO_RESOLUTION,
            ).from(ENTRY_IDENTIFICATION)
            .join(INVENTORY_ENTRY)
            .on(INVENTORY_ENTRY.ID.eq(ENTRY_IDENTIFICATION.ENTRY_ID))
            .where(
                lower(INVENTORY_ENTRY.HASH)
                    .eq(normalized)
                    .and(ENTRY_IDENTIFICATION.IDENTIFICATION_VERSION.ge(minIdentificationVersion)),
            ).orderBy(ENTRY_IDENTIFICATION.ACCEPTED_AT.desc())
            .limit(1)
            .fetchOne { record ->
                CachedHashIdentification(
                    mediaId = record.get(ENTRY_IDENTIFICATION.MEDIA_ID)!!,
                    resolution = record.get(ENTRY_IDENTIFICATION.VIDEO_RESOLUTION),
                )
            }
    }

    @Transactional
    fun acceptCached(snapshot: EntrySnapshot, cached: CachedHashIdentification): IdentificationOutcome {
        val entry = entry(snapshot.command) ?: return IdentificationOutcome.SKIPPED
        val targetVersion = snapshot.command.policy.identificationVersion
        if (accepted(entry.id!!, targetVersion)) {
            return IdentificationOutcome.SKIPPED
        }
        verifyLease(snapshot, entry)
        dsl
            .insertInto(ENTRY_IDENTIFICATION)
            .set(ENTRY_IDENTIFICATION.ENTRY_ID, entry.id)
            .set(ENTRY_IDENTIFICATION.MEDIA_ID, cached.mediaId)
            .set(ENTRY_IDENTIFICATION.SCAN_EPOCH, snapshot.command.scope.epoch)
            .set(ENTRY_IDENTIFICATION.MODEL, snapshot.command.policy.model)
            .set(ENTRY_IDENTIFICATION.PROMPT_VERSION, snapshot.command.policy.promptVersion)
            .set(ENTRY_IDENTIFICATION.EVIDENCE_SUMMARY, "Matched by info-hash consensus from existing identification")
            .set(ENTRY_IDENTIFICATION.VIDEO_RESOLUTION, cached.resolution)
            .set(ENTRY_IDENTIFICATION.IDENTIFICATION_VERSION, targetVersion)
            .onConflict(ENTRY_IDENTIFICATION.ENTRY_ID)
            .doUpdate()
            .set(ENTRY_IDENTIFICATION.MEDIA_ID, cached.mediaId)
            .set(ENTRY_IDENTIFICATION.SCAN_EPOCH, snapshot.command.scope.epoch)
            .set(ENTRY_IDENTIFICATION.MODEL, snapshot.command.policy.model)
            .set(ENTRY_IDENTIFICATION.PROMPT_VERSION, snapshot.command.policy.promptVersion)
            .set(ENTRY_IDENTIFICATION.EVIDENCE_SUMMARY, "Matched by info-hash consensus from existing identification")
            .set(ENTRY_IDENTIFICATION.VIDEO_RESOLUTION, cached.resolution)
            .set(ENTRY_IDENTIFICATION.IDENTIFICATION_VERSION, targetVersion)
            .where(ENTRY_IDENTIFICATION.IDENTIFICATION_VERSION.lt(targetVersion))
            .execute()
        dsl
            .deleteFrom(IDENTIFICATION_OBSERVATION)
            .where(IDENTIFICATION_OBSERVATION.ENTRY_ID.eq(entry.id))
            .execute()
        releaseLease(snapshot.command.entryId)
        return IdentificationOutcome.IDENTIFIED
    }

    fun selectOutdatedMedia(metadataVersion: Int, limit: Int): List<Long> = dsl
        .select(MEDIA.TMDB_ID)
        .from(MEDIA)
        .where(MEDIA.TYPE.eq("movie").and(MEDIA.METADATA_VERSION.lt(metadataVersion)))
        .orderBy(MEDIA.ID)
        .limit(limit)
        .fetch(MEDIA.TMDB_ID)
        .filterNotNull()

    @Transactional
    fun refreshMediaMetadata(media: MovieMetadata, metadataVersion: Int): Int = dsl
        .update(MEDIA)
        .set(MEDIA.IMDB_ID, media.imdbId)
        .set(MEDIA.TITLE, media.title)
        .set(MEDIA.YEAR, media.year)
        .set(MEDIA.BACKDROP_URL, media.backdropUrl)
        .set(MEDIA.YOUTUBE_TRAILER_KEY, media.youtubeTrailerKey)
        .set(MEDIA.METADATA_VERSION, metadataVersion)
        .where(
            MEDIA.TYPE
                .eq("movie")
                .and(MEDIA.TMDB_ID.eq(media.tmdbId))
                .and(MEDIA.METADATA_VERSION.lt(metadataVersion)),
        ).execute()

    @Transactional
    fun completedOutcome(command: IdentificationCommand): IdentificationOutcome {
        entry(command) ?: return IdentificationOutcome.SKIPPED
        return terminalOutcome(command) ?: IdentificationOutcome.SKIPPED
    }

    @Transactional
    fun unresolved(snapshot: EntrySnapshot, reason: String): IdentificationOutcome {
        val entry = entry(snapshot.command) ?: return IdentificationOutcome.SKIPPED
        if (accepted(entry.id!!, snapshot.command.policy.identificationVersion)) {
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

    private fun verifyLease(snapshot: EntrySnapshot, entry: InventoryEntryRecord) {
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

    private fun entry(command: IdentificationCommand): InventoryEntryRecord? {
        val request = command.scope.request
        val parent =
            dsl
                .selectFrom(LINKED_ACCOUNT)
                .where(
                    LINKED_ACCOUNT.ID
                        .eq(request.connectionId)
                        .and(LINKED_ACCOUNT.USER_ID.eq(request.userId)),
                ).forUpdate()
                .fetchOne() ?: throw IdentificationWriteRejected()
        if (parent.authorizationGeneration != request.authorizationGeneration) {
            throw IdentificationWriteRejected()
        }
        val scan =
            dsl
                .selectFrom(INVENTORY_SYNC)
                .where(INVENTORY_SYNC.ACCOUNT_ID.eq(parent.id))
                .forUpdate()
                .fetchOne()
                ?: throw IdentificationWriteRejected()
        if (scan.scanEpoch != command.scope.epoch || scan.scanCompleted != true ||
            scan.scanOpen != false
        ) {
            throw IdentificationWriteRejected()
        }
        return dsl
            .selectFrom(INVENTORY_ENTRY)
            .where(
                INVENTORY_ENTRY.ID
                    .eq(command.entryId)
                    .and(INVENTORY_ENTRY.ACCOUNT_ID.eq(parent.id)),
            ).forUpdate()
            .fetchOne()
    }

    private fun accepted(entryId: UUID, identificationVersion: Int): Boolean = dsl.fetchExists(
        ENTRY_IDENTIFICATION,
        ENTRY_IDENTIFICATION.ENTRY_ID
            .eq(entryId)
            .and(ENTRY_IDENTIFICATION.IDENTIFICATION_VERSION.ge(identificationVersion)),
    )
}
