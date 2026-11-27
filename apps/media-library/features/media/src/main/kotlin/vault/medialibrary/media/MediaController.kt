package vault.medialibrary.media

import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import vault.medialibrary.identity.AppPrincipal
import java.util.UUID

@RestController
@RequestMapping("/api")
internal class MediaController(private val media: MediaRepository) {
    @GetMapping("/media")
    fun list(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @RequestParam(defaultValue = "movie")
        @Pattern(regexp = "movie")
        type: String,
        @RequestParam(defaultValue = "RECENT")
        sort: MediaSort,
        @RequestParam(defaultValue = "")
        @Size(max = 150)
        search: String,
        @RequestParam(required = false)
        @Size(max = 512)
        cursor: String?,
        @RequestParam(defaultValue = "48")
        @Min(1)
        @Max(100)
        limit: Int,
    ): CursorPage<MediaSummary> = media.list(principal.userId, type, sort, search, cursor, limit)

    @GetMapping("/media/{id}/entries")
    fun entries(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @PathVariable
        id: UUID,
        @RequestParam(required = false)
        @Size(max = 512)
        cursor: String?,
        @RequestParam(defaultValue = "48")
        @Min(1)
        @Max(100)
        limit: Int,
    ): CursorPage<EntrySummary> = media.entriesForMedia(principal.userId, id, cursor, limit)

    @GetMapping("/entries/unlinked")
    fun unidentified(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @RequestParam(required = false)
        @Size(max = 512)
        cursor: String?,
        @RequestParam(defaultValue = "48")
        @Min(1)
        @Max(100)
        limit: Int,
    ): CursorPage<EntrySummary> = media.unidentifiedEntries(principal.userId, cursor, limit)
}
