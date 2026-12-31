package vault.medialibrary.library

import java.net.URI
import java.time.LocalDate
import java.util.UUID

@Suppress("EnumEntryName")
enum class MediaType { movie, }

class LibraryMovieNotFoundException : RuntimeException("Library movie not found")

class InventoryAccountNotFoundException : RuntimeException("Inventory account not found")

data class LibraryMovie(
    val id: UUID,
    val type: MediaType,
    val title: String,
    val backdropUrl: URI?,
    val youtubeTrailerKey: String?,
    val logoUrl: URI? = null,
    val watchStatus: WatchStatus = WatchStatus.NONE,
    val releasedDate: LocalDate?,
    val runtimeMinutes: Int?,
    val genres: List<String>,
) {
    val watched: Boolean get() = watchStatus == WatchStatus.WATCHED
}

data class LibraryCopy(
    val id: UUID,
    val connectionId: UUID,
    val name: String,
    val sizeBytes: Long,
    val videoResolution: String?,
)
