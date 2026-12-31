package vault.medialibrary.identification.persistence

import org.jooq.DSLContext
import org.jooq.impl.DSL.lower
import org.jooq.impl.DSL.trueCondition
import org.springframework.stereotype.Repository
import vault.medialibrary.inventory.ScanScope
import vault.medialibrary.inventory.persistence.identifiedCopies
import vault.medialibrary.inventory.persistence.publishedEntries
import vault.medialibrary.jooq.tables.references.ENTRY_IDENTIFICATION
import vault.medialibrary.jooq.tables.references.IDENTIFICATION_OBSERVATION
import vault.medialibrary.jooq.tables.references.INVENTORY_ENTRY
import vault.medialibrary.jooq.tables.references.INVENTORY_SYNC
import vault.medialibrary.jooq.tables.references.LINKED_ACCOUNT
import java.util.UUID

data class CachedHashIdentification(
    val mediaId: UUID,
    val model: String,
    val promptVersion: String,
)

private val INFO_HASH_PATTERN = Regex("^[a-f0-9]{40}$")
private val DEGENERATE_HASHES =
    setOf(
        "da39a3ee5e6b4b0d3255bfef95601890afd80709", // sha1("")
        "0".repeat(40),
    )

internal fun unresolvedAt(version: Int) = IDENTIFICATION_OBSERVATION.STATUS
    .eq(ObservationStatus.UNRESOLVED.name)
    .and(IDENTIFICATION_OBSERVATION.IDENTIFICATION_VERSION.ge(version))

@Repository
class IdentificationQueries(private val dsl: DSLContext) {
    fun select(scope: ScanScope, after: UUID?, limit: Int, identificationVersion: Int = 1): List<UUID> = dsl
        .select(INVENTORY_ENTRY.ID)
        .from(publishedEntries(scope.request.userId))
        .where(INVENTORY_ENTRY.ACCOUNT_ID.eq(scope.request.connectionId))
        .and(LINKED_ACCOUNT.AUTHORIZATION_GENERATION.eq(scope.request.authorizationGeneration))
        .and(INVENTORY_SYNC.COMPLETED_EPOCH.eq(scope.epoch))
        .and(after?.let(INVENTORY_ENTRY.ID::gt) ?: trueCondition())
        .andNotExists(
            dsl
                .selectOne()
                .from(IDENTIFICATION_OBSERVATION)
                .where(IDENTIFICATION_OBSERVATION.ENTRY_ID.eq(INVENTORY_ENTRY.ID))
                .and(unresolvedAt(identificationVersion)),
        ).andNotExists(
            dsl
                .selectOne()
                .from(ENTRY_IDENTIFICATION)
                .where(ENTRY_IDENTIFICATION.ENTRY_ID.eq(INVENTORY_ENTRY.ID))
                .and(ENTRY_IDENTIFICATION.IDENTIFICATION_VERSION.ge(identificationVersion)),
        ).orderBy(INVENTORY_ENTRY.ID)
        .limit(limit)
        .fetch(INVENTORY_ENTRY.ID)
        .filterNotNull()

    /** Only independent, visible decisions in the same user's library can support reuse. */
    fun findAcceptedByHash(userId: UUID, hash: String, minIdentificationVersion: Int): CachedHashIdentification? {
        val normalized = hash.trim().lowercase()
        if (!INFO_HASH_PATTERN.matches(normalized) || normalized in DEGENERATE_HASHES) {
            return null
        }
        return dsl
            .select(ENTRY_IDENTIFICATION.MEDIA_ID, ENTRY_IDENTIFICATION.MODEL, ENTRY_IDENTIFICATION.PROMPT_VERSION)
            .distinctOn(ENTRY_IDENTIFICATION.MEDIA_ID)
            .from(identifiedCopies(userId))
            .where(lower(INVENTORY_ENTRY.HASH).eq(normalized))
            .and(ENTRY_IDENTIFICATION.REUSED.isFalse)
            .and(ENTRY_IDENTIFICATION.IDENTIFICATION_VERSION.ge(minIdentificationVersion))
            .orderBy(
                ENTRY_IDENTIFICATION.MEDIA_ID,
                ENTRY_IDENTIFICATION.ACCEPTED_AT.desc(),
                ENTRY_IDENTIFICATION.ENTRY_ID,
            ).limit(2)
            .fetch {
                CachedHashIdentification(
                    requireNotNull(it.value1()),
                    requireNotNull(it.value2()),
                    requireNotNull(it.value3()),
                )
            }.singleOrNull()
    }
}
