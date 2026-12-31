package vault.medialibrary.inventory.persistence

import vault.medialibrary.jooq.tables.references.ENTRY_IDENTIFICATION
import vault.medialibrary.jooq.tables.references.INVENTORY_ENTRY
import vault.medialibrary.jooq.tables.references.INVENTORY_SYNC
import vault.medialibrary.jooq.tables.references.LINKED_ACCOUNT
import java.util.UUID

/** Published entries for one owner, including accounts awaiting reconnection. */
fun publishedEntries(ownerId: UUID) = LINKED_ACCOUNT
    .join(INVENTORY_SYNC)
    .on(INVENTORY_SYNC.ACCOUNT_ID.eq(LINKED_ACCOUNT.ID))
    .join(INVENTORY_ENTRY)
    .on(INVENTORY_ENTRY.ACCOUNT_ID.eq(LINKED_ACCOUNT.ID))
    .and(LINKED_ACCOUNT.USER_ID.eq(ownerId))
    .and(INVENTORY_ENTRY.LAST_SEEN_EPOCH.eq(INVENTORY_SYNC.COMPLETED_EPOCH))

/** Published copies with an accepted movie, shared by library, playback and same-owner reuse. */
fun identifiedCopies(ownerId: UUID) = publishedEntries(ownerId)
    .join(ENTRY_IDENTIFICATION)
    .on(ENTRY_IDENTIFICATION.ENTRY_ID.eq(INVENTORY_ENTRY.ID))
