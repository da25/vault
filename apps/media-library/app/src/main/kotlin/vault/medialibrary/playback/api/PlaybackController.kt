package vault.medialibrary.playback.api

import io.swagger.v3.oas.annotations.Hidden
import jakarta.validation.Valid
import org.springframework.http.CacheControl
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestMethod
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import vault.medialibrary.identity.AppPrincipal
import vault.medialibrary.playback.PlaybackService
import java.net.URI

@RestController
internal class PlaybackController(private val playback: PlaybackService) {
    @PostMapping(
        "/api/playbacks",
        consumes = [MediaType.APPLICATION_JSON_VALUE],
        produces = [MediaType.APPLICATION_JSON_VALUE],
    )
    @ResponseStatus(HttpStatus.CREATED)
    fun createPlayback(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @Valid
        @RequestBody
        request: CreatePlaybackRequest,
    ): PlaybackLink {
        val ticket = playback.create(principal.userId, request.copyId, request.intent)
        return PlaybackLink(URI.create("$STREAMS_PATH/${ticket.token}"), ticket.expiresAt)
    }

    @Hidden
    @RequestMapping(path = ["$STREAMS_PATH/{ticket}"], method = [RequestMethod.GET, RequestMethod.HEAD])
    fun stream(
        @PathVariable
        ticket: String,
    ): ResponseEntity<Void> {
        val target = playback.redeem(ticket)
        return ResponseEntity
            .status(HttpStatus.TEMPORARY_REDIRECT)
            .cacheControl(CacheControl.noStore())
            .header("Referrer-Policy", "no-referrer")
            .location(target)
            .build()
    }

    private companion object {
        const val STREAMS_PATH = "/api/playback/streams"
    }
}
