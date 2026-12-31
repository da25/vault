package vault.medialibrary.web

data class Items<T>(val items: List<T> = emptyList())

data class CursorPage<out T>(
    val items: List<T> = emptyList(),
    val nextCursor: String? = null,
)

class InvalidCursorException : RuntimeException("Invalid pagination cursor")
