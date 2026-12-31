package vault.medialibrary.library.api

import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.Size
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import vault.medialibrary.identity.AppPrincipal
import vault.medialibrary.library.LibraryCopy
import vault.medialibrary.library.LibraryFilter
import vault.medialibrary.library.LibraryMovie
import vault.medialibrary.library.LibrarySort
import vault.medialibrary.library.MediaType
import vault.medialibrary.library.WatchedFilter
import vault.medialibrary.library.query.LibraryQueries
import vault.medialibrary.web.CursorPage
import java.util.UUID
import org.springframework.http.MediaType as HttpMediaType

private const val MOVIES_PATH = "/api/library/movies"
private const val CONNECTION_ID_PARAM = "connectionId"
private const val MAX_SEARCH_LENGTH = 150
private const val MAX_CONNECTION_FILTERS = 100
private const val MAX_CURSOR_LENGTH = 512
private const val DEFAULT_PAGE_LIMIT = "48"
private const val MAX_PAGE_LIMIT = 100L

@RestController
@RequestMapping(MOVIES_PATH, produces = [HttpMediaType.APPLICATION_JSON_VALUE])
internal class LibraryController(private val library: LibraryQueries) {
    @GetMapping
    fun listLibraryMovies(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @RequestParam(defaultValue = "movie")
        type: MediaType,
        @RequestParam(defaultValue = "RECENT")
        sort: LibrarySort,
        @RequestParam(defaultValue = "ALL")
        watched: WatchedFilter,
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
    ): CursorPage<LibraryMovie> = library.list(
        principal.userId,
        LibraryFilter(type, sort, watched, search.trim(), connectionIds),
        cursor,
        limit,
    )

    @GetMapping("/{id}")
    fun getLibraryMovie(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @PathVariable
        id: UUID,
    ): LibraryMovie = library.get(principal.userId, id)

    @GetMapping("/{id}/copies")
    fun listLibraryCopies(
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
    ): CursorPage<LibraryCopy> = library.listCopies(principal.userId, id, cursor, limit, connectionIds)
}
