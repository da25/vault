package vault.medialibrary.playback.query

import org.jooq.DSLContext
import org.springframework.stereotype.Repository
import vault.medialibrary.connection.AuthorizedAccount
import vault.medialibrary.connection.LinkedAccountId
import vault.medialibrary.connection.OwnerId
import vault.medialibrary.inventory.persistence.identifiedCopies
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.jooq.tables.references.ENTRY_IDENTIFICATION
import vault.medialibrary.jooq.tables.references.INVENTORY_ENTRY
import vault.medialibrary.jooq.tables.references.LINKED_ACCOUNT
import java.util.UUID

data class PlaybackCopy(
    val movieId: UUID,
    val account: AuthorizedAccount,
    val provider: ServiceProvider,
    val sourceId: String,
    val reauthorizationRequired: Boolean,
)

@Repository
class PlaybackQueries(private val dsl: DSLContext) {
    fun findOwnedCopy(userId: UUID, copyId: UUID): PlaybackCopy? = dsl
        .select(
            ENTRY_IDENTIFICATION.MEDIA_ID,
            LINKED_ACCOUNT.ID,
            LINKED_ACCOUNT.AUTHORIZATION_GENERATION,
            LINKED_ACCOUNT.PROVIDER,
            LINKED_ACCOUNT.REAUTHORIZATION_REQUIRED,
            INVENTORY_ENTRY.SOURCE_ID,
        ).from(identifiedCopies(userId))
        .where(INVENTORY_ENTRY.ID.eq(copyId))
        .fetchOne { row ->
            PlaybackCopy(
                requireNotNull(row[ENTRY_IDENTIFICATION.MEDIA_ID]),
                AuthorizedAccount(
                    OwnerId(userId),
                    LinkedAccountId(requireNotNull(row[LINKED_ACCOUNT.ID])),
                    requireNotNull(row[LINKED_ACCOUNT.AUTHORIZATION_GENERATION]),
                ),
                requireNotNull(row[LINKED_ACCOUNT.PROVIDER]),
                requireNotNull(row[INVENTORY_ENTRY.SOURCE_ID]),
                requireNotNull(row[LINKED_ACCOUNT.REAUTHORIZATION_REQUIRED]),
            )
        }
}
