package vault.medialibrary.inventory

import io.github.oshai.kotlinlogging.KotlinLogging
import org.jooq.DSLContext
import org.jooq.impl.DSL.excluded
import org.jooq.impl.DSL.field
import org.jooq.impl.DSL.row
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import vault.medialibrary.DebridInventoryEntry
import vault.medialibrary.connection.ConnectionNotFound
import vault.medialibrary.connection.ConnectionReauthorizationRequired
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.jooq.tables.records.DebridConnectionRecord
import vault.medialibrary.jooq.tables.references.DEBRID_CONNECTION
import vault.medialibrary.jooq.tables.references.DEBRID_ENTRY
import vault.medialibrary.jooq.tables.references.SERVICE_CONNECTION
import vault.medialibrary.persistence.databaseNow
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.ZoneOffset.UTC
import java.util.UUID

private val logger = KotlinLogging.logger {}

@Repository
class InventoryRepository(private val dsl: DSLContext) {
    fun allScanRequests(userId: UUID, policy: ScanPolicy): List<ScanRequest> {
        val connections =
            dsl
                .select(
                    SERVICE_CONNECTION.ID,
                    SERVICE_CONNECTION.AUTHORIZATION_GENERATION,
                ).from(SERVICE_CONNECTION)
                .join(DEBRID_CONNECTION)
                .on(DEBRID_CONNECTION.ID.eq(SERVICE_CONNECTION.ID))
                .where(
                    SERVICE_CONNECTION.USER_ID
                        .eq(userId)
                        .and(SERVICE_CONNECTION.PROVIDER.eq(ServiceProvider.real_debrid)),
                ).orderBy(DEBRID_CONNECTION.ID)
                .fetch()
        return connections.map { connection ->
            ScanRequest(
                userId = userId,
                connectionId = requireNotNull(connection[SERVICE_CONNECTION.ID]),
                authorizationGeneration = requireNotNull(connection[SERVICE_CONNECTION.AUTHORIZATION_GENERATION]),
                policy = policy,
            )
        }
    }

    fun scanRequests(userId: UUID, connectionIds: Set<UUID>, policy: ScanPolicy): List<ScanRequest> {
        val connections =
            dsl
                .select(
                    SERVICE_CONNECTION.ID,
                    SERVICE_CONNECTION.AUTHORIZATION_GENERATION,
                    SERVICE_CONNECTION.REAUTHORIZATION_REQUIRED,
                ).from(SERVICE_CONNECTION)
                .join(DEBRID_CONNECTION)
                .on(DEBRID_CONNECTION.ID.eq(SERVICE_CONNECTION.ID))
                .where(
                    SERVICE_CONNECTION.ID
                        .`in`(connectionIds)
                        .and(SERVICE_CONNECTION.USER_ID.eq(userId))
                        .and(SERVICE_CONNECTION.PROVIDER.eq(ServiceProvider.real_debrid)),
                ).orderBy(DEBRID_CONNECTION.ID)
                .fetch()
        if (connections.size != connectionIds.size) {
            throw ConnectionNotFound()
        }
        if (connections.any { it[SERVICE_CONNECTION.REAUTHORIZATION_REQUIRED] == true }) {
            throw ConnectionReauthorizationRequired()
        }
        return connections.map { connection ->
            ScanRequest(
                userId = userId,
                connectionId = requireNotNull(connection[SERVICE_CONNECTION.ID]),
                authorizationGeneration = requireNotNull(connection[SERVICE_CONNECTION.AUTHORIZATION_GENERATION]),
                policy = policy,
            )
        }
    }

    // Lost acknowledgements leave harmless sequence gaps; initialization rejects older epochs.
    fun allocateEpoch(): Long = dsl
        .select(field("nextval('inventory_epoch_seq')", Long::class.java))
        .fetchSingle()
        .value1()!!

    @Transactional
    fun initialize(scope: ScanScope) {
        val connection = owned(scope.request)
        if (connection.scanEpoch!! > scope.epoch) {
            throw StaleInventoryScan()
        }
        if (connection.scanEpoch == scope.epoch) {
            if (!connection.scanOpen!! && !connection.scanCompleted!!) {
                throw StaleInventoryScan()
            }
            return
        }
        connection.scanEpoch = scope.epoch
        connection.scanOpen = true
        connection.scanCompleted = false
        connection.scanAttempt = 0
        connection.scanId = null
        connection.scanLeaseUntil = null
        connection.store()
    }

    @Transactional
    fun begin(scope: ScanScope, number: Int, deadline: Instant): ScanAttempt? {
        require(number > 0)
        val connection = current(scope)
        if (connection.scanCompleted!!) {
            return null
        }
        if (!connection.scanOpen!! || number < connection.scanAttempt!! || !deadline.isAfter(dsl.databaseNow())) {
            throw StaleInventoryScan()
        }
        if (number > connection.scanAttempt!!) {
            connection.scanAttempt = number
            connection.scanId =
                dsl
                    .select(field("uuidv7()", UUID::class.java))
                    .fetchSingle()
                    .value1()
            connection.scanLeaseUntil = deadline.atOffset(UTC)
            connection.store()
        }
        return ScanAttempt(scope, requireNotNull(connection.scanId), number).also { writable(it, connection) }
    }

    @Transactional
    fun savePage(attempt: ScanAttempt, entries: List<DebridInventoryEntry>) {
        val unfinished = entries.firstOrNull { it.status != "downloaded" }
        if (unfinished != null) {
            logger.atWarn {
                message = "Inventory page rejected because an entry is not downloaded"
                payload =
                    mapOf(
                        "connectionId" to attempt.scope.request.connectionId,
                        "epoch" to attempt.scope.epoch,
                        "sourceId" to unfinished.sourceId,
                        "status" to unfinished.status,
                    )
            }
            throw InventoryNotDownloaded()
        }
        writable(attempt)
        if (entries.isEmpty()) {
            return
        }
        val changed =
            dsl
                .insertInto(
                    DEBRID_ENTRY,
                    DEBRID_ENTRY.CONNECTION_ID,
                    DEBRID_ENTRY.SOURCE_ID,
                    DEBRID_ENTRY.NAME,
                    DEBRID_ENTRY.HASH,
                    DEBRID_ENTRY.SIZE_BYTES,
                    DEBRID_ENTRY.STATUS,
                    DEBRID_ENTRY.ADDED_AT,
                    DEBRID_ENTRY.COMPLETED_AT,
                    DEBRID_ENTRY.LAST_SEEN_SCAN_ID,
                    DEBRID_ENTRY.LAST_SEEN_EPOCH,
                ).valuesOfRows(
                    entries.map {
                        row(
                            attempt.scope.request.connectionId,
                            it.sourceId,
                            it.name,
                            it.hash,
                            it.sizeBytes,
                            it.status,
                            it.addedAt.atOffset(UTC),
                            it.completedAt?.atOffset(UTC),
                            attempt.id,
                            attempt.scope.epoch,
                        )
                    },
                ).onConflict(DEBRID_ENTRY.CONNECTION_ID, DEBRID_ENTRY.SOURCE_ID)
                .doUpdate()
                .set(DEBRID_ENTRY.LAST_SEEN_SCAN_ID, excluded(DEBRID_ENTRY.LAST_SEEN_SCAN_ID))
                .set(DEBRID_ENTRY.LAST_SEEN_EPOCH, excluded(DEBRID_ENTRY.LAST_SEEN_EPOCH))
                .where(DEBRID_ENTRY.LAST_SEEN_SCAN_ID.isDistinctFrom(attempt.id))
                .returning(DEBRID_ENTRY.ID)
                .fetch()
                .size
        if (changed != entries.size) {
            throw UnstableInventory()
        }
    }

    @Transactional
    fun finish(attempt: ScanAttempt): Long {
        val connection = current(attempt.scope)
        if (connection.scanCompleted!! && connection.scanId == attempt.id) {
            return 0L
        }
        writable(attempt, connection)
        // Clean up any partial-attempt orphans written earlier in this same epoch by a failed attempt.
        dsl
            .deleteFrom(DEBRID_ENTRY)
            .where(
                DEBRID_ENTRY.CONNECTION_ID
                    .eq(attempt.scope.request.connectionId)
                    .and(DEBRID_ENTRY.LAST_SEEN_EPOCH.eq(attempt.scope.epoch))
                    .and(DEBRID_ENTRY.LAST_SEEN_SCAN_ID.isDistinctFrom(attempt.id)),
            ).execute()
        val removed =
            dsl
                .selectCount()
                .from(DEBRID_ENTRY)
                .where(
                    DEBRID_ENTRY.CONNECTION_ID
                        .eq(attempt.scope.request.connectionId)
                        .and(DEBRID_ENTRY.LAST_SEEN_EPOCH.ge(connection.completedEpoch!!))
                        .and(DEBRID_ENTRY.LAST_SEEN_EPOCH.lt(attempt.scope.epoch)),
                ).fetchOne(0, Long::class.java) ?: 0L
        connection.completedEpoch = attempt.scope.epoch
        connection.scanCompleted = true
        connection.scanOpen = false
        connection.lastSyncedAt = OffsetDateTime.ofInstant(dsl.databaseNow(), ZoneOffset.UTC)
        connection.store()
        return removed
    }

    @Transactional
    fun purgeStaleEntries(batchSize: Int = 500): Int {
        require(batchSize > 0)
        val staleIds =
            dsl
                .select(DEBRID_ENTRY.ID)
                .from(DEBRID_ENTRY)
                .join(DEBRID_CONNECTION)
                .on(DEBRID_CONNECTION.ID.eq(DEBRID_ENTRY.CONNECTION_ID))
                .where(DEBRID_ENTRY.LAST_SEEN_EPOCH.lt(DEBRID_CONNECTION.COMPLETED_EPOCH))
                .limit(batchSize)
                .fetch(DEBRID_ENTRY.ID)
                .filterNotNull()
        if (staleIds.isEmpty()) {
            return 0
        }
        return dsl
            .deleteFrom(DEBRID_ENTRY)
            .where(DEBRID_ENTRY.ID.`in`(staleIds))
            .execute()
    }

    @Transactional
    fun close(scope: ScanScope) {
        val parent =
            dsl
                .selectFrom(SERVICE_CONNECTION)
                .where(
                    SERVICE_CONNECTION.ID
                        .eq(scope.request.connectionId)
                        .and(SERVICE_CONNECTION.USER_ID.eq(scope.request.userId))
                        .and(SERVICE_CONNECTION.AUTHORIZATION_GENERATION.eq(scope.request.authorizationGeneration)),
                ).forUpdate()
                .fetchOne() ?: return
        dsl
            .update(DEBRID_CONNECTION)
            .set(DEBRID_CONNECTION.SCAN_OPEN, false)
            .where(
                DEBRID_CONNECTION.ID
                    .eq(parent.id)
                    .and(DEBRID_CONNECTION.SCAN_EPOCH.eq(scope.epoch)),
            ).execute()
    }

    private fun owned(request: ScanRequest): DebridConnectionRecord {
        val parent =
            dsl
                .selectFrom(SERVICE_CONNECTION)
                .where(
                    SERVICE_CONNECTION.ID
                        .eq(request.connectionId)
                        .and(SERVICE_CONNECTION.USER_ID.eq(request.userId))
                        .and(SERVICE_CONNECTION.PROVIDER.eq(ServiceProvider.real_debrid)),
                ).forUpdate()
                .fetchOne() ?: throw ConnectionNotFound()
        if (parent.authorizationGeneration != request.authorizationGeneration) {
            throw StaleInventoryScan()
        }
        // Same parent -> extension lock order as reauthorization; check the clock only after both locks.
        return dsl
            .selectFrom(DEBRID_CONNECTION)
            .where(DEBRID_CONNECTION.ID.eq(parent.id))
            .forUpdate()
            .fetchOne() ?: throw ConnectionNotFound()
    }

    private fun current(scope: ScanScope): DebridConnectionRecord = owned(scope.request).also {
        if (it.scanEpoch != scope.epoch) {
            throw StaleInventoryScan()
        }
    }

    private fun writable(attempt: ScanAttempt, connection: DebridConnectionRecord = current(attempt.scope)) {
        if (!connection.scanOpen!! || connection.scanCompleted!! || connection.scanId != attempt.id ||
            connection.scanAttempt != attempt.number ||
            !connection.scanLeaseUntil!!
                .toInstant()
                .isAfter(dsl.databaseNow())
        ) {
            throw StaleInventoryScan()
        }
    }
}
