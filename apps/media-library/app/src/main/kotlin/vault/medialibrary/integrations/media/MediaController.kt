package vault.medialibrary.integrations.media

import org.springframework.http.HttpStatus
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException
import vault.medialibrary.identity.AppPrincipal
import vault.medialibrary.library.MediaDetail
import vault.medialibrary.library.WatchStatus
import vault.medialibrary.library.query.LibraryQueries
import vault.medialibrary.watchlist.simkl.WatchStatusWriter
import java.util.UUID

data class UpdateWatchStatusRequest(val status: WatchStatus)

@RestController
@RequestMapping("/api/media")
class MediaController(
    private val media: LibraryQueries,
    private val enrichment: MediaEnrichmentService,
    private val resolver: MediaResolveService,
    private val watchStatusWriter: WatchStatusWriter,
) {
    @GetMapping("/{id}")
    fun getMedia(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @PathVariable
        id: UUID,
    ): MediaDetail = media.detail(principal.userId, id)

    @GetMapping("/{id}/enrichment")
    fun getMediaEnrichment(
        @PathVariable
        id: UUID,
    ): MediaEnrichment = enrichment.getEnrichment(id)

    @PostMapping("/resolve")
    fun resolveMedia(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @RequestBody
        request: MediaResolveRequest,
    ): MediaResolveResponse = resolver.resolve(principal.userId, request)

    @PutMapping("/{id}/watch-status")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun updateWatchStatus(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @PathVariable
        id: UUID,
        @RequestBody
        request: UpdateWatchStatusRequest,
    ) {
        if (request.status == WatchStatus.DROPPED) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported watch status: DROPPED")
        }
        watchStatusWriter.updateMovieStatus(principal.userId, id, request.status)
    }
}
