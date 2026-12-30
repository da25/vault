package vault.medialibrary.inventory.persistence

import org.jooq.DSLContext
import org.jooq.impl.DSL.field
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import vault.medialibrary.connection.ConnectionNotFoundException
import vault.medialibrary.connection.ConnectionReauthorizationRequiredException
import vault.medialibrary.connection.provider.ServiceCatalog
import vault.medialibrary.inventory.InventoryItem
import vault.medialibrary.inventory.ScanAttempt
import vault.medialibrary.inventory.ScanPolicy
import vault.medialibrary.inventory.ScanRequest
import vault.medialibrary.inventory.ScanScope
import vault.medialibrary.inventory.ScanStart
import vault.medialibrary.inventory.StaleInventoryScanException
import vault.medialibrary.jooq.tables.records.InventorySyncRecord
import vault.medialibrary.jooq.tables.references.INVENTORY_SYNC
import vault.medialibrary.jooq.tables.references.LINKED_ACCOUNT
import vault.medialibrary.persistence.databaseNow
import vault.medialibrary.persistence.databaseTimestamp
import java.time.Instant
import java.time.ZoneOffset.UTC
import java.util.UUID

data class ScanTarget(
    val connectionId: UUID,
    val generation: UUID,
    val requiresReauthorization: Boolean,
)

@Repository
class InventoryScanRepository(
    private val dsl: DSLContext,
    private val services: ServiceCatalog,
) {
    private val publication = InventoryPublication(dsl)

    fun scanTargets(userId: UUID, connectionIds: Set<UUID>): List<ScanTarget> {
        val connections =
            dsl
                .select(
                    LINKED_ACCOUNT.ID,
                    LINKED_ACCOUNT.AUTHORIZATION_GENERATION,
                    LINKED_ACCOUNT.REAUTHORIZATION_REQUIRED,
                ).from(LINKED_ACCOUNT)
                .join(INVENTORY_SYNC)
                .on(INVENTORY_SYNC.ACCOUNT_ID.eq(LINKED_ACCOUNT.ID))
                .where(
                    LINKED_ACCOUNT.ID
                        .`in`(connectionIds)
                        .and(LINKED_ACCOUNT.USER_ID.eq(userId))
                        .and(LINKED_ACCOUNT.PROVIDER.`in`(services.inventoryServices)),
                ).orderBy(INVENTORY_SYNC.ACCOUNT_ID)
                .fetch { row ->
                    ScanTarget(
                        requireNotNull(row[LINKED_ACCOUNT.ID]),
                        requireNotNull(row[LINKED_ACCOUNT.AUTHORIZATION_GENERATION]),
                        requireNotNull(row[LINKED_ACCOUNT.REAUTHORIZATION_REQUIRED]),
                    )
                }
        if (connections.size != connectionIds.size) {
            throw ConnectionNotFoundException()
        }
        return connections
    }

    fun currentRequest(userId: UUID, connectionId: UUID, policy: ScanPolicy): ScanRequest {
        val target = scanTargets(userId, setOf(connectionId)).single()
        if (target.requiresReauthorization) {
            throw ConnectionReauthorizationRequiredException()
        }
        return ScanRequest(userId, connectionId, target.generation, policy)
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
            throw StaleInventoryScanException()
        }
        if (connection.scanEpoch == scope.epoch) {
            if (!connection.scanOpen!! && !connection.scanCompleted!!) {
                throw StaleInventoryScanException()
            }
            return
        }
        publication.discard(scope.request.connectionId)
        connection.scanEpoch = scope.epoch
        connection.scanOpen = true
        connection.scanCompleted = false
        connection.removedCount = 0L
        connection.scanAttempt = 0
        connection.scanId = null
        connection.scanLeaseUntil = null
        connection.store()
    }

    @Transactional
    fun begin(scope: ScanScope, number: Int, deadline: Instant): ScanStart {
        require(number > 0)
        val connection = current(scope)
        if (connection.scanCompleted!!) {
            return ScanStart.Published(requireNotNull(connection.removedCount))
        }
        if (!connection.scanOpen!! || number < connection.scanAttempt!! || !deadline.isAfter(dsl.databaseNow())) {
            throw StaleInventoryScanException()
        }
        if (number > connection.scanAttempt!!) {
            if (connection.scanId != null) {
                publication.discard(scope.request.connectionId)
            }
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
    fun stagePage(attempt: ScanAttempt, entries: List<InventoryItem>) {
        writable(attempt)
        publication.stage(attempt.scope.request.connectionId, entries)
    }

    @Transactional
    fun publish(attempt: ScanAttempt, expectedDownloads: Int): Long {
        val connection = current(attempt.scope)
        if (connection.scanCompleted!! && connection.scanId == attempt.id) {
            return requireNotNull(connection.removedCount)
        }
        writable(attempt, connection)
        val removed = publication.merge(
            attempt.scope.request.connectionId,
            attempt.scope.epoch,
            connection.completedEpoch!!,
            expectedDownloads,
        )
        // A lease expiring during the merge must roll back the entire publication.
        val updated = dsl
            .update(INVENTORY_SYNC)
            .set(INVENTORY_SYNC.COMPLETED_EPOCH, attempt.scope.epoch)
            .set(INVENTORY_SYNC.SCAN_COMPLETED, true)
            .set(INVENTORY_SYNC.REMOVED_COUNT, removed)
            .set(INVENTORY_SYNC.SCAN_OPEN, false)
            .set(INVENTORY_SYNC.LAST_SYNCED_AT, databaseTimestamp())
            .where(INVENTORY_SYNC.ACCOUNT_ID.eq(attempt.scope.request.connectionId))
            .and(INVENTORY_SYNC.SCAN_LEASE_UNTIL.gt(databaseTimestamp()))
            .execute()
        if (updated != 1) {
            throw StaleInventoryScanException()
        }
        return removed
    }

    @Transactional
    fun close(scope: ScanScope) {
        val parent =
            dsl
                .select(LINKED_ACCOUNT.ID)
                .from(LINKED_ACCOUNT)
                .where(
                    LINKED_ACCOUNT.ID
                        .eq(scope.request.connectionId)
                        .and(LINKED_ACCOUNT.USER_ID.eq(scope.request.userId))
                        .and(LINKED_ACCOUNT.AUTHORIZATION_GENERATION.eq(scope.request.authorizationGeneration)),
                ).forUpdate()
                .fetchOne() ?: return
        val closed = dsl
            .update(INVENTORY_SYNC)
            .set(INVENTORY_SYNC.SCAN_OPEN, false)
            .where(
                INVENTORY_SYNC.ACCOUNT_ID
                    .eq(parent[LINKED_ACCOUNT.ID])
                    .and(INVENTORY_SYNC.SCAN_EPOCH.eq(scope.epoch))
                    .and(INVENTORY_SYNC.SCAN_OPEN.isTrue),
            ).execute()
        if (closed == 1) {
            publication.discard(scope.request.connectionId)
        }
    }

    private fun owned(request: ScanRequest): InventorySyncRecord {
        val parent =
            dsl
                .select(
                    LINKED_ACCOUNT.ID,
                    LINKED_ACCOUNT.AUTHORIZATION_GENERATION,
                    LINKED_ACCOUNT.REAUTHORIZATION_REQUIRED,
                ).from(LINKED_ACCOUNT)
                .where(
                    LINKED_ACCOUNT.ID
                        .eq(request.connectionId)
                        .and(LINKED_ACCOUNT.USER_ID.eq(request.userId))
                        .and(LINKED_ACCOUNT.PROVIDER.`in`(services.inventoryServices)),
                ).forUpdate()
                .fetchOne() ?: throw ConnectionNotFoundException()
        if (parent[LINKED_ACCOUNT.AUTHORIZATION_GENERATION] != request.authorizationGeneration) {
            throw StaleInventoryScanException()
        }
        if (parent[LINKED_ACCOUNT.REAUTHORIZATION_REQUIRED] == true) {
            throw ConnectionReauthorizationRequiredException()
        }
        // Same parent -> extension lock order as reauthorization; check the clock only after both locks.
        return dsl
            .selectFrom(INVENTORY_SYNC)
            .where(INVENTORY_SYNC.ACCOUNT_ID.eq(parent[LINKED_ACCOUNT.ID]))
            .forUpdate()
            .fetchOne() ?: throw ConnectionNotFoundException()
    }

    private fun current(scope: ScanScope): InventorySyncRecord = owned(scope.request).also {
        if (it.scanEpoch != scope.epoch) {
            throw StaleInventoryScanException()
        }
    }

    private fun writable(attempt: ScanAttempt, connection: InventorySyncRecord = current(attempt.scope)) {
        if (!connection.scanOpen!! || connection.scanCompleted!! || connection.scanId != attempt.id ||
            connection.scanAttempt != attempt.number ||
            !connection.scanLeaseUntil!!
                .toInstant()
                .isAfter(dsl.databaseNow())
        ) {
            throw StaleInventoryScanException()
        }
    }
}
