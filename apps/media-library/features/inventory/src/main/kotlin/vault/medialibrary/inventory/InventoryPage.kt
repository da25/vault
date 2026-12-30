package vault.medialibrary.inventory

import java.time.Instant

data class InventoryItem(
    val sourceId: String,
    val name: String,
    val infoHash: String,
    val sizeBytes: Long,
    val available: Boolean,
    val addedAt: Instant,
    val completedAt: Instant? = null,
)

data class InventoryPage(
    val entries: List<InventoryItem>,
    val totalCount: Long?,
)
