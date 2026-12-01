package vault.medialibrary.playback

import org.jooq.DSLContext
import org.springframework.stereotype.Repository
import vault.medialibrary.ConnectionRef
import vault.medialibrary.jooq.tables.references.DEBRID_CONNECTION
import vault.medialibrary.jooq.tables.references.DEBRID_ENTRY
import vault.medialibrary.jooq.tables.references.ENTRY_IDENTIFICATION
import vault.medialibrary.jooq.tables.references.SERVICE_CONNECTION
import java.util.UUID

@Repository
class PlaybackRepository(private val dsl: DSLContext) {
    fun findOwnedEntry(userId: UUID, entryId: UUID): PlayableEntry? = dsl
        .select(
            DEBRID_ENTRY.ID,
            SERVICE_CONNECTION.USER_ID,
            DEBRID_ENTRY.CONNECTION_ID,
            SERVICE_CONNECTION.AUTHORIZATION_GENERATION,
            DEBRID_ENTRY.NAME,
            DEBRID_ENTRY.SOURCE_ID,
        ).from(DEBRID_ENTRY)
        .join(DEBRID_CONNECTION)
        .on(DEBRID_CONNECTION.ID.eq(DEBRID_ENTRY.CONNECTION_ID))
        .join(ENTRY_IDENTIFICATION)
        .on(ENTRY_IDENTIFICATION.ENTRY_ID.eq(DEBRID_ENTRY.ID))
        .join(SERVICE_CONNECTION)
        .on(SERVICE_CONNECTION.ID.eq(DEBRID_ENTRY.CONNECTION_ID))
        .where(
            SERVICE_CONNECTION.USER_ID
                .eq(userId)
                .and(DEBRID_ENTRY.ID.eq(entryId))
                .and(DEBRID_ENTRY.LAST_SEEN_EPOCH.ge(DEBRID_CONNECTION.COMPLETED_EPOCH)),
        ).fetchOne { row ->
            PlayableEntry(
                id = requireNotNull(row[DEBRID_ENTRY.ID]),
                connection =
                ConnectionRef(
                    userId = requireNotNull(row[SERVICE_CONNECTION.USER_ID]),
                    connectionId = requireNotNull(row[DEBRID_ENTRY.CONNECTION_ID]),
                    authorizationGeneration = requireNotNull(row[SERVICE_CONNECTION.AUTHORIZATION_GENERATION]),
                ),
                name = requireNotNull(row[DEBRID_ENTRY.NAME]),
                sourceId = requireNotNull(row[DEBRID_ENTRY.SOURCE_ID]),
            )
        }

    fun isActive(entryId: UUID, connectionId: UUID, authorizationGeneration: UUID): Boolean = dsl.fetchExists(
        dsl
            .selectOne()
            .from(DEBRID_ENTRY)
            .join(DEBRID_CONNECTION)
            .on(DEBRID_CONNECTION.ID.eq(DEBRID_ENTRY.CONNECTION_ID))
            .join(ENTRY_IDENTIFICATION)
            .on(ENTRY_IDENTIFICATION.ENTRY_ID.eq(DEBRID_ENTRY.ID))
            .join(SERVICE_CONNECTION)
            .on(SERVICE_CONNECTION.ID.eq(DEBRID_ENTRY.CONNECTION_ID))
            .where(
                DEBRID_ENTRY.ID
                    .eq(entryId)
                    .and(SERVICE_CONNECTION.ID.eq(connectionId))
                    .and(SERVICE_CONNECTION.AUTHORIZATION_GENERATION.eq(authorizationGeneration))
                    .and(DEBRID_ENTRY.LAST_SEEN_EPOCH.ge(DEBRID_CONNECTION.COMPLETED_EPOCH)),
            ),
    )
}
