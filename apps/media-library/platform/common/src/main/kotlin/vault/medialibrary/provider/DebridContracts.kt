package vault.medialibrary.provider

import java.time.Instant

/** Base failure for upstream debrid provider errors (safe public messages only; never raw upstream bodies). */
open class DebridProviderFailure(message: String) : RuntimeException(message)

/** Provider-neutral snapshot of one downloaded inventory entry from a debrid account. */
data class DebridInventoryEntry(
    val sourceId: String,
    val name: String,
    val hash: String,
    val sizeBytes: Long,
    val status: String,
    val addedAt: Instant,
    val completedAt: Instant? = null,
)

data class DebridInventoryPage(
    val entries: List<DebridInventoryEntry>,
    val totalCount: Long?,
)

data class PlayableFile(
    val id: Int,
    val path: String,
    val bytes: Long,
    val selected: Boolean,
)

data class PlayableSource(
    val files: List<PlayableFile>,
    val links: List<String>,
)

data class ResolvedStream(
    val filename: String,
    val downloadUrl: String,
)
