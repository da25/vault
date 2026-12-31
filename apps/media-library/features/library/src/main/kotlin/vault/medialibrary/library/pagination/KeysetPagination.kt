package vault.medialibrary.library.pagination

import vault.medialibrary.web.CursorPage

internal fun <R, T> keysetPage(
    rows: List<R>,
    limit: Int,
    transform: (R) -> T,
    cursorOf: (R) -> LibraryCursor,
): CursorPage<T> {
    require(limit > 0)
    val pageRows = rows.take(limit)
    val nextCursor = if (rows.size > limit) {
        CursorCodec.encode(cursorOf(pageRows.last()))
    } else {
        null
    }
    return CursorPage(items = pageRows.map(transform), nextCursor = nextCursor)
}
