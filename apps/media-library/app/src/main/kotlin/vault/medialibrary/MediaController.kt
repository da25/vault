package vault.medialibrary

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
import java.util.UUID

data class UpdateWatchStatusRequest(val status: WatchStatusUpdate)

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
        watchStatusWriter.updateMovieStatus(principal.userId, id, request.status)
    }
}
