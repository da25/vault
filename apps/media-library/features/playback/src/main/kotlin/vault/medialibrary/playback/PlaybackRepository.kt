package vault.medialibrary.playback

import org.jooq.DSLContext
import org.springframework.stereotype.Repository
import vault.medialibrary.ConnectionRef
import vault.medialibrary.jooq.tables.references.ENTRY_IDENTIFICATION
import vault.medialibrary.jooq.tables.references.INVENTORY_ENTRY
import vault.medialibrary.jooq.tables.references.INVENTORY_SYNC
import vault.medialibrary.jooq.tables.references.LINKED_ACCOUNT
import java.util.UUID

@Repository
class PlaybackRepository(private val dsl: DSLContext) {
    fun findOwnedEntry(userId: UUID, entryId: UUID): PlayableEntry? = dsl
        .select(
            INVENTORY_ENTRY.ID,
            ENTRY_IDENTIFICATION.MEDIA_ID,
            LINKED_ACCOUNT.USER_ID,
            INVENTORY_ENTRY.ACCOUNT_ID,
            LINKED_ACCOUNT.AUTHORIZATION_GENERATION,
            INVENTORY_ENTRY.NAME,
            INVENTORY_ENTRY.SOURCE_ID,
        ).from(INVENTORY_ENTRY)
        .join(INVENTORY_SYNC)
        .on(INVENTORY_SYNC.ACCOUNT_ID.eq(INVENTORY_ENTRY.ACCOUNT_ID))
        .join(ENTRY_IDENTIFICATION)
        .on(ENTRY_IDENTIFICATION.ENTRY_ID.eq(INVENTORY_ENTRY.ID))
        .join(LINKED_ACCOUNT)
        .on(LINKED_ACCOUNT.ID.eq(INVENTORY_ENTRY.ACCOUNT_ID))
        .where(
            LINKED_ACCOUNT.USER_ID
                .eq(userId)
                .and(INVENTORY_ENTRY.ID.eq(entryId))
                .and(INVENTORY_ENTRY.LAST_SEEN_EPOCH.ge(INVENTORY_SYNC.COMPLETED_EPOCH)),
        ).fetchOne { row ->
            PlayableEntry(
                id = requireNotNull(row[INVENTORY_ENTRY.ID]),
                mediaId = requireNotNull(row[ENTRY_IDENTIFICATION.MEDIA_ID]),
                connection =
                ConnectionRef(
                    userId = requireNotNull(row[LINKED_ACCOUNT.USER_ID]),
                    connectionId = requireNotNull(row[INVENTORY_ENTRY.ACCOUNT_ID]),
                    authorizationGeneration = requireNotNull(row[LINKED_ACCOUNT.AUTHORIZATION_GENERATION]),
                ),
                name = requireNotNull(row[INVENTORY_ENTRY.NAME]),
                sourceId = requireNotNull(row[INVENTORY_ENTRY.SOURCE_ID]),
            )
        }

    fun isActive(entryId: UUID, connectionId: UUID, authorizationGeneration: UUID): Boolean = dsl.fetchExists(
        dsl
            .selectOne()
            .from(INVENTORY_ENTRY)
            .join(INVENTORY_SYNC)
            .on(INVENTORY_SYNC.ACCOUNT_ID.eq(INVENTORY_ENTRY.ACCOUNT_ID))
            .join(ENTRY_IDENTIFICATION)
            .on(ENTRY_IDENTIFICATION.ENTRY_ID.eq(INVENTORY_ENTRY.ID))
            .join(LINKED_ACCOUNT)
            .on(LINKED_ACCOUNT.ID.eq(INVENTORY_ENTRY.ACCOUNT_ID))
            .where(
                INVENTORY_ENTRY.ID
                    .eq(entryId)
                    .and(LINKED_ACCOUNT.ID.eq(connectionId))
                    .and(LINKED_ACCOUNT.AUTHORIZATION_GENERATION.eq(authorizationGeneration))
                    .and(INVENTORY_ENTRY.LAST_SEEN_EPOCH.ge(INVENTORY_SYNC.COMPLETED_EPOCH)),
            ),
    )
}
