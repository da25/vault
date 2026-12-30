package vault.medialibrary.library

import java.net.URI
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.UUID

data class MediaExternalIds(
    val simklId: Long? = null,
    val simklSlug: String? = null,
    val simklUrl: URI? = null,
    val tmdbId: Long? = null,
    val imdbId: String? = null,
)

data class MediaDetail(
    val id: UUID,
    val type: MediaType,
    val title: String,
    val year: Int? = null,
    val overview: String? = null,
    val director: String? = null,
    val certification: String? = null,
    val releasedDate: LocalDate? = null,
    val runtimeMinutes: Int? = null,
    val genres: List<String> = emptyList(),
    val backdropUrl: URI? = null,
    val posterUrl: URI? = null,
    val logoUrl: URI? = null,
    val youtubeTrailerKey: String? = null,
    val watchStatus: WatchStatus = WatchStatus.NONE,
    val watched: Boolean = false,
    val watchedAt: OffsetDateTime? = null,
    val externalIds: MediaExternalIds = MediaExternalIds(),
    val entries: List<LibraryCopy> = emptyList(),
)
