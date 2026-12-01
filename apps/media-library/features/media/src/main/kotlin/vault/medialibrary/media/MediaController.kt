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

@RestController
@RequestMapping("/api/media", produces = [HttpMediaType.APPLICATION_JSON_VALUE])
internal class MediaController(private val media: MediaRepository) {
    @GetMapping
    fun listMedia(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @RequestParam(defaultValue = "movie")
        type: MediaType,
        @RequestParam(defaultValue = "RECENT")
        sort: MediaSort,
        @RequestParam(defaultValue = "")
        @Size(max = 150)
        search: String,
        @RequestParam(name = "connectionId", defaultValue = "")
        @Size(max = 100)
        connectionIds: Set<UUID>,
        @RequestParam(required = false)
        @Size(max = 512)
        cursor: String?,
        @RequestParam(defaultValue = "48")
        @Min(1)
        @Max(100)
        limit: Int,
    ): CursorPage<Media> = media.list(principal.userId, type, sort, search, cursor, limit, connectionIds)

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
        @RequestParam(name = "connectionId", defaultValue = "")
        @Size(max = 100)
        connectionIds: Set<UUID>,
        @RequestParam(required = false)
        @Size(max = 512)
        cursor: String?,
        @RequestParam(defaultValue = "48")
        @Min(1)
        @Max(100)
        limit: Int,
    ): CursorPage<MediaEntry> = media.entriesForMedia(principal.userId, id, cursor, limit, connectionIds)
}
