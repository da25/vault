package vault.medialibrary.sync.api

import jakarta.validation.Valid
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.Size
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import vault.medialibrary.identity.AppPrincipal
import vault.medialibrary.sync.CreateSyncRequest
import vault.medialibrary.sync.Sync
import vault.medialibrary.sync.SyncState
import vault.medialibrary.sync.execution.SyncCommands
import vault.medialibrary.sync.execution.SyncQueries
import vault.medialibrary.sync.execution.SyncSubmission
import vault.medialibrary.web.CursorPage
import java.util.UUID

private const val MAX_CURSOR_LENGTH = 512
private const val DEFAULT_PAGE_LIMIT = "20"
private const val MAX_PAGE_LIMIT = 50L

@RestController
@RequestMapping(SyncController.PATH, produces = [MediaType.APPLICATION_JSON_VALUE])
internal class SyncController(
    private val commands: SyncCommands,
    private val queries: SyncQueries,
) {
    @PostMapping(consumes = [MediaType.APPLICATION_JSON_VALUE])
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun createSync(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @Valid
        @RequestBody
        request: CreateSyncRequest,
    ): SyncSubmission = commands.start(principal.userId, request.connectionIds)

    @GetMapping
    fun listSyncs(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @RequestParam(required = false)
        connectionId: UUID?,
        @RequestParam(required = false)
        status: SyncState?,
        @RequestParam(required = false)
        @Size(max = MAX_CURSOR_LENGTH)
        cursor: String?,
        @RequestParam(defaultValue = DEFAULT_PAGE_LIMIT)
        @Min(1)
        @Max(MAX_PAGE_LIMIT)
        limit: Int,
    ): CursorPage<Sync> = queries.list(principal.userId, connectionId, status, limit, cursor)

    @GetMapping("/{id}")
    fun getSync(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @RequestParam
        connectionId: UUID,
        @PathVariable
        id: UUID,
    ): Sync = queries.get(principal.userId, connectionId, id)

    @PostMapping("/{id}/cancel")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun cancelSync(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @RequestParam
        connectionId: UUID,
        @PathVariable
        id: UUID,
    ): Sync = commands.cancel(principal.userId, connectionId, id)

    companion object {
        const val PATH = "/api/syncs"
    }
}
