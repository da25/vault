package vault.medialibrary.media

import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.Size
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import vault.medialibrary.CursorPage
import vault.medialibrary.identity.AppPrincipal
import java.util.UUID
import org.springframework.http.MediaType as HttpMediaType

private const val MEDIA_PATH = "/api/media"
private const val CONNECTION_ID_PARAM = "connectionId"
private const val MAX_SEARCH_LENGTH = 150
private const val MAX_CONNECTION_FILTERS = 100
private const val MAX_CURSOR_LENGTH = 512
private const val DEFAULT_PAGE_LIMIT = "48"
private const val MAX_PAGE_LIMIT = 100L

@RestController
@RequestMapping(MEDIA_PATH, produces = [HttpMediaType.APPLICATION_JSON_VALUE])
internal class MediaController(private val media: MediaRepository) {
    @GetMapping
    fun listMedia(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @RequestParam(defaultValue = "movie")
        type: MediaType,
        @RequestParam(defaultValue = "RECENT")
        sort: MediaSort,
        @RequestParam(defaultValue = "ALL")
        watched: MediaWatchedFilter,
        @RequestParam(defaultValue = "")
        @Size(max = MAX_SEARCH_LENGTH)
        search: String,
        @RequestParam(name = CONNECTION_ID_PARAM, defaultValue = "")
        @Size(max = MAX_CONNECTION_FILTERS)
        connectionIds: Set<UUID>,
        @RequestParam(required = false)
        @Size(max = MAX_CURSOR_LENGTH)
        cursor: String?,
        @RequestParam(defaultValue = DEFAULT_PAGE_LIMIT)
        @Min(1)
        @Max(MAX_PAGE_LIMIT)
        limit: Int,
    ): CursorPage<Media> = media.list(principal.userId, type, sort, search, cursor, limit, connectionIds, watched)

    @GetMapping("/{id}")
    fun getMedia(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @PathVariable
        id: UUID,
    ): Media = media.get(principal.userId, id)

    @GetMapping("/{id}/entries")
    fun listMediaEntries(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @PathVariable
        id: UUID,
        @RequestParam(name = CONNECTION_ID_PARAM, defaultValue = "")
        @Size(max = MAX_CONNECTION_FILTERS)
        connectionIds: Set<UUID>,
        @RequestParam(required = false)
        @Size(max = MAX_CURSOR_LENGTH)
        cursor: String?,
        @RequestParam(defaultValue = DEFAULT_PAGE_LIMIT)
        @Min(1)
        @Max(MAX_PAGE_LIMIT)
        limit: Int,
    ): CursorPage<MediaEntry> = media.entriesForMedia(principal.userId, id, cursor, limit, connectionIds)
}
