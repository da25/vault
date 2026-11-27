package vault.medialibrary.connection

import tools.jackson.databind.JsonNode
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.jooq.tables.records.ServiceConnectionRecord
import vault.medialibrary.provider.DebridInventoryPage
import vault.medialibrary.provider.PlayableSource
import vault.medialibrary.provider.ResolvedStream
import java.util.UUID

/** Pull capability: lists paginated inventory entries from a connected debrid account. */
interface InventorySource {
    fun listPage(
        userId: UUID,
        connectionId: UUID,
        page: Int,
        limit: Int,
        authorizationGeneration: UUID? = null,
    ): DebridInventoryPage
}

/** Provider-specific implementation of [InventorySource], receiving an ownership- and generation-fenced connection. */
interface ProviderInventorySource {
    val provider: ServiceProvider

    fun listPage(connection: ServiceConnectionRecord, page: Int, limit: Int): DebridInventoryPage
}

/** Evidence capability: fetches sanitized source metadata for media identification (no links or credentials). */
fun interface SourceDetailsReader {
    fun readDetails(userId: UUID, connectionId: UUID, authorizationGeneration: UUID, sourceId: String): JsonNode
}

/** Provider-specific implementation of [SourceDetailsReader], receiving an ownership- and generation-fenced connection. */
interface ProviderSourceDetailsReader {
    val provider: ServiceProvider

    fun readDetails(connection: ServiceConnectionRecord, sourceId: String): JsonNode
}

/** Playback capability: resolves playable files and direct stream links for a connected entry. */
interface PlaybackSource {
    fun playableSource(
        userId: UUID,
        connectionId: UUID,
        authorizationGeneration: UUID,
        sourceId: String,
    ): PlayableSource

    fun resolveStream(userId: UUID, connectionId: UUID, authorizationGeneration: UUID, link: String): ResolvedStream
}

/** Provider-specific implementation of [PlaybackSource], receiving an ownership- and generation-fenced connection. */
interface ProviderPlaybackSource {
    val provider: ServiceProvider

    fun playableSource(connection: ServiceConnectionRecord, sourceId: String): PlayableSource

    fun resolveStream(connection: ServiceConnectionRecord, link: String): ResolvedStream
}

/** Maintenance capability for purging expired pending provider authorization rows. */
fun interface ExpiredAuthorizationCleaner {
    fun deleteExpired(): Int
}
