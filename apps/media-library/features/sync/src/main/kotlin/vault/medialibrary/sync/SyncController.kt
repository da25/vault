package vault.medialibrary.sync

import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import vault.medialibrary.identity.AppPrincipal
import java.util.UUID

@RestController
@RequestMapping("/api/sync")
internal class SyncController(private val sync: SyncService) {
    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun start(
        @AuthenticationPrincipal
        principal: AppPrincipal,
    ): SyncStarted = sync.start(principal.userId)

    @PostMapping("/auto")
    fun autoStart(
        @AuthenticationPrincipal
        principal: AppPrincipal,
    ): ResponseEntity<SyncStarted> {
        val started = sync.autoStart(principal.userId)
        return if (started != null) {
            ResponseEntity.accepted().body(started)
        } else {
            ResponseEntity.noContent().build()
        }
    }

    @PostMapping("/{runId}/cancel")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun cancel(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @PathVariable
        runId: UUID,
    ) {
        sync.cancel(principal.userId, runId)
    }

    @GetMapping("/current")
    fun current(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @RequestParam(required = false)
        runId: UUID?,
    ): SyncStatus = sync.current(principal.userId, runId)
}
