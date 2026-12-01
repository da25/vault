package vault.medialibrary

sealed interface ItemCollection<T> {
    val items: List<T>
}

data class Items<T>(override val items: List<T> = emptyList()) : ItemCollection<T>

data class CursorPage<T>(
    override val items: List<T> = emptyList(),
    val nextCursor: String? = null,
) : ItemCollection<T> {
    companion object {
        fun <R, T> fromLimitPlusOne(
            rows: List<R>,
            limit: Int,
            transform: (R) -> T,
            cursorOf: (R) -> String,
        ): CursorPage<T> {
            val hasMore = rows.size > limit
            val pageRows =
                if (hasMore) {
                    rows.subList(0, limit)
                } else {
                    rows
                }
            val nextCursor =
                if (hasMore && pageRows.isNotEmpty()) {
                    cursorOf(pageRows.last())
                } else {
                    null
                }
            return CursorPage(items = pageRows.map(transform), nextCursor = nextCursor)
        }
    }
}
