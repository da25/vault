package vault.medialibrary.library.query

import org.jooq.DSLContext
import org.jooq.impl.DSL
import vault.medialibrary.inventory.persistence.identifiedCopies
import vault.medialibrary.jooq.tables.references.INVENTORY_SYNC
import vault.medialibrary.jooq.tables.references.LINKED_ACCOUNT
import vault.medialibrary.library.InventoryAccountNotFoundException
import java.util.UUID

// Inventory accounts keep their sync row and last publication while waiting for reauthorization.
internal fun DSLContext.visibleCopies(userId: UUID, accountIds: Set<UUID> = emptySet()) = run {
    val owned = LINKED_ACCOUNT.USER_ID.eq(userId)
    val accounts = LINKED_ACCOUNT.join(INVENTORY_SYNC).on(INVENTORY_SYNC.ACCOUNT_ID.eq(LINKED_ACCOUNT.ID))
    val selected = if (accountIds.isEmpty()) {
        DSL.noCondition()
    } else {
        val condition = LINKED_ACCOUNT.ID.`in`(accountIds)
        if (fetchCount(selectOne().from(accounts).where(owned.and(condition))) != accountIds.size) {
            throw InventoryAccountNotFoundException()
        }
        condition
    }
    identifiedCopies(userId).and(selected)
}
