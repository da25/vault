package vault.medialibrary.inventory.persistence

import org.jooq.DSLContext
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import vault.medialibrary.jooq.tables.references.INVENTORY_ENTRY
import vault.medialibrary.jooq.tables.references.INVENTORY_SYNC

@Repository
class InventoryCleanup(private val dsl: DSLContext) {
    // A returning copy may still be staged. Leave the account alone until its scan closes.
    @Transactional
    fun purgeStaleEntries(batchSize: Int = 500): Int {
        require(batchSize > 0)
        val staleIds =
            dsl
                .select(INVENTORY_ENTRY.ID)
                .from(INVENTORY_ENTRY)
                .join(INVENTORY_SYNC)
                .on(INVENTORY_SYNC.ACCOUNT_ID.eq(INVENTORY_ENTRY.ACCOUNT_ID))
                .where(INVENTORY_ENTRY.LAST_SEEN_EPOCH.lt(INVENTORY_SYNC.COMPLETED_EPOCH))
                .and(INVENTORY_SYNC.SCAN_OPEN.isFalse)
                .orderBy(INVENTORY_ENTRY.ID)
                .limit(batchSize)
                .forUpdate()
                .of(INVENTORY_SYNC, INVENTORY_ENTRY)
                .skipLocked()
                .fetch(INVENTORY_ENTRY.ID)
                .filterNotNull()
        if (staleIds.isEmpty()) {
            return 0
        }
        return dsl
            .deleteFrom(INVENTORY_ENTRY)
            .where(INVENTORY_ENTRY.ID.`in`(staleIds))
            .execute()
    }
}
