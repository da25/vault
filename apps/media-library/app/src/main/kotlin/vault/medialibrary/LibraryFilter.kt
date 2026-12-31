package vault.medialibrary.library

import java.util.UUID

enum class LibrarySort { RECENT, TITLE }

enum class WatchedFilter { ALL, UNWATCHED, WATCHED }

data class LibraryFilter(
    val type: MediaType = MediaType.movie,
    val sort: LibrarySort = LibrarySort.RECENT,
    val watched: WatchedFilter = WatchedFilter.ALL,
    val search: String = "",
    val connectionIds: Set<UUID> = emptySet(),
)
