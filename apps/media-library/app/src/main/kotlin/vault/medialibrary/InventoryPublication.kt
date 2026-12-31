package vault.medialibrary.inventory.persistence

import org.jooq.DSLContext
import org.jooq.impl.DSL.excluded
import org.jooq.impl.DSL.inline
import org.jooq.impl.DSL.row
import vault.medialibrary.inventory.InventoryItem
import vault.medialibrary.inventory.UnstableInventoryException
import vault.medialibrary.jooq.tables.references.INVENTORY_ENTRY
import vault.medialibrary.jooq.tables.references.INVENTORY_SCAN_ITEM
import java.time.ZoneOffset.UTC
import java.util.UUID

/** Called only inside the scan transaction, after locking and checking this account's scan. */
internal class InventoryPublication(private val dsl: DSLContext) {
    fun discard(accountId: UUID) {
        dsl
            .deleteFrom(INVENTORY_SCAN_ITEM)
            .where(INVENTORY_SCAN_ITEM.ACCOUNT_ID.eq(accountId))
            .execute()
    }

    fun stage(accountId: UUID, items: List<InventoryItem>) {
        if (items.isEmpty()) {
            return
        }
        require(items.all { it.available }) { "Only downloaded copies can be staged" }
        val inserted = dsl
            .insertInto(
                INVENTORY_SCAN_ITEM,
                INVENTORY_SCAN_ITEM.ACCOUNT_ID,
                INVENTORY_SCAN_ITEM.SOURCE_ID,
                INVENTORY_SCAN_ITEM.NAME,
                INVENTORY_SCAN_ITEM.HASH,
                INVENTORY_SCAN_ITEM.SIZE_BYTES,
                INVENTORY_SCAN_ITEM.ADDED_AT,
                INVENTORY_SCAN_ITEM.COMPLETED_AT,
            ).valuesOfRows(
                items.map {
                    row(
                        accountId,
                        it.sourceId,
                        it.name,
                        it.infoHash,
                        it.sizeBytes,
                        it.addedAt.atOffset(UTC),
                        it.completedAt?.atOffset(UTC),
                    )
                },
            ).onConflictDoNothing()
            .execute()
        if (inserted != items.size) {
            throw UnstableInventoryException()
        }
    }

    fun merge(accountId: UUID, epoch: Long, previousEpoch: Long, expectedDownloads: Int): Long {
        // Retain the original entry ID, first observed metadata and any identification.
        val merged = dsl
            .insertInto(
                INVENTORY_ENTRY,
                INVENTORY_ENTRY.ACCOUNT_ID,
                INVENTORY_ENTRY.SOURCE_ID,
                INVENTORY_ENTRY.NAME,
                INVENTORY_ENTRY.HASH,
                INVENTORY_ENTRY.SIZE_BYTES,
                INVENTORY_ENTRY.STATUS,
                INVENTORY_ENTRY.ADDED_AT,
                INVENTORY_ENTRY.COMPLETED_AT,
                INVENTORY_ENTRY.LAST_SEEN_EPOCH,
            ).select(
                dsl
                    .select(
                        INVENTORY_SCAN_ITEM.ACCOUNT_ID,
                        INVENTORY_SCAN_ITEM.SOURCE_ID,
                        INVENTORY_SCAN_ITEM.NAME,
                        INVENTORY_SCAN_ITEM.HASH,
                        INVENTORY_SCAN_ITEM.SIZE_BYTES,
                        inline("downloaded"),
                        INVENTORY_SCAN_ITEM.ADDED_AT,
                        INVENTORY_SCAN_ITEM.COMPLETED_AT,
                        inline(epoch),
                    ).from(INVENTORY_SCAN_ITEM)
                    .where(INVENTORY_SCAN_ITEM.ACCOUNT_ID.eq(accountId)),
            ).onConflict(INVENTORY_ENTRY.ACCOUNT_ID, INVENTORY_ENTRY.SOURCE_ID)
            .doUpdate()
            .set(INVENTORY_ENTRY.LAST_SEEN_EPOCH, excluded(INVENTORY_ENTRY.LAST_SEEN_EPOCH))
            .execute()
        if (merged != expectedDownloads) {
            throw UnstableInventoryException()
        }
        discard(accountId)
        // Only previously published entries left behind by this merge count as removals.
        return dsl
            .selectCount()
            .from(INVENTORY_ENTRY)
            .where(INVENTORY_ENTRY.ACCOUNT_ID.eq(accountId))
            .and(INVENTORY_ENTRY.LAST_SEEN_EPOCH.eq(previousEpoch))
            .fetchSingle()
            .value1()
            .toLong()
    }
}
