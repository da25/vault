package vault.medialibrary.playback

import io.swagger.v3.oas.annotations.Hidden
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.springframework.http.CacheControl
import org.springframework.http.ContentDisposition
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestMethod
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.servlet.support.ServletUriComponentsBuilder
import vault.medialibrary.identity.AppPrincipal
import java.util.UUID

@RestController
class PlaybackController(
    private val playback: PlaybackService,
    private val settings: PlaybackSettings,
) {
    @GetMapping("/api/media/{id}/entry-sizes")
    fun entrySizes(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @PathVariable
        id: UUID,
    ): List<EntrySize> = playback.entrySizes(principal.userId, id)

    @PostMapping("/api/playback")
    fun play(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @Valid
        @RequestBody
        request: PlayRequest,
    ): PlayResult = playback.resolve(principal.userId, request.entryId, request.fileId)

    @Hidden
    @GetMapping("$PLAYLISTS_PATH/{ticket}.m3u8")
    fun playlist(
        @PathVariable
        ticket: String,
        request: HttpServletRequest,
    ): ResponseEntity<String> {
        val origin = ServletUriComponentsBuilder
            .fromRequestUri(request)
            .replacePath(null)
            .build()
            .toUriString()
        val body = playback.renderPlaylist(ticket, origin)
        return ResponseEntity
            .ok()
            .cacheControl(CacheControl.noStore())
            .header("Referrer-Policy", "no-referrer")
            .header(
                HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition
                    .attachment()
                    .filename(settings.playlistFilename)
                    .build()
                    .toString(),
            ).contentType(PLAYLIST_MEDIA_TYPE)
            .body(body)
    }

    @Hidden
    @RequestMapping(path = ["$STREAMS_PATH/{ticket}"], method = [RequestMethod.GET, RequestMethod.HEAD])
    fun stream(
        @PathVariable
        ticket: String,
    ): ResponseEntity<Void> {
        val target = playback.resolveStream(ticket)
        return ResponseEntity
            .status(HttpStatus.TEMPORARY_REDIRECT)
            .cacheControl(CacheControl.noStore())
            .header("Referrer-Policy", "no-referrer")
            .location(target)
            .build()
    }

    companion object {
        const val PLAYLISTS_PATH = "/api/playback/playlists"
        const val STREAMS_PATH = "/api/playback/streams"
        private val PLAYLIST_MEDIA_TYPE = MediaType("audio", "x-mpegurl", Charsets.UTF_8)
    }
}
