package vault.medialibrary.inventory.scan

import vault.medialibrary.inventory.InventoryItem
import vault.medialibrary.inventory.InventoryPage
import vault.medialibrary.inventory.UnstableInventoryException

/** Pagination covers every provider row, even when an unfinished copy is ineligible for publication. */
internal class ScanProgress(private val pageSize: Int) {
    private var expected: Long? = null
    private val seen = mutableSetOf<String>()
    val observed: Int get() = seen.size
    val skipped: Int get() = observed - downloaded
    var downloaded = 0
        private set
    var nextPage = 1
        private set
    var complete = false
        private set

    fun accept(page: InventoryPage): List<InventoryItem> {
        check(!complete)
        val total = page.totalCount ?: expected
        if (page.entries.size > pageSize || (expected != null && total != expected)) {
            throw UnstableInventoryException()
        }
        expected = total
        val available = mutableListOf<InventoryItem>()
        for (item in page.entries) {
            if (!seen.add(item.sourceId)) {
                throw UnstableInventoryException()
            }
            if (item.available) {
                available.add(item)
            }
        }
        val shortPage = page.entries.size < pageSize
        if (total != null && (observed > total || (shortPage && observed.toLong() != total))) {
            throw UnstableInventoryException()
        }
        downloaded += available.size
        complete = shortPage || observed.toLong() == total
        if (!complete) {
            nextPage = Math.incrementExact(nextPage)
        }
        return available
    }
}
