package vault.medialibrary.web

import io.grpc.Status
import io.grpc.StatusRuntimeException
import io.temporal.api.errordetails.v1.NamespaceNotFoundFailure
import io.temporal.client.WorkflowExecutionAlreadyStarted
import io.temporal.client.WorkflowNotFoundException
import io.temporal.client.WorkflowServiceException
import io.temporal.serviceclient.StatusUtils
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.ProblemDetail
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import vault.medialibrary.sync.SyncController
import java.net.URI
import java.util.concurrent.TimeoutException

@RestControllerAdvice(assignableTypes = [SyncController::class])
internal class SyncExceptionHandler {
    @ExceptionHandler(WorkflowExecutionAlreadyStarted::class)
    fun active(): ResponseEntity<ProblemDetail> = problem(
        HttpStatus.CONFLICT,
        "sync-active",
        "A sync is already running; inspect /api/sync/current",
    )

    @ExceptionHandler(WorkflowNotFoundException::class)
    fun missing(error: WorkflowNotFoundException): ResponseEntity<ProblemDetail> {
        val rpc = error.cause as? StatusRuntimeException
        if (rpc != null && StatusUtils.hasFailure(rpc, NamespaceNotFoundFailure::class.java)) {
            return problem(
                HttpStatus.SERVICE_UNAVAILABLE,
                "temporal-unavailable",
                "The Temporal namespace is unavailable",
            )
        }
        return problem(HttpStatus.NOT_FOUND, "sync-not-found", "No retained sync execution was found")
    }

    @ExceptionHandler(TimeoutException::class)
    fun timeout(): ResponseEntity<ProblemDetail> = problem(
        HttpStatus.SERVICE_UNAVAILABLE,
        "temporal-unavailable",
        "The sync result is temporarily unavailable",
    )

    @ExceptionHandler(WorkflowServiceException::class, StatusRuntimeException::class)
    fun failure(error: RuntimeException, method: HttpMethod): ResponseEntity<ProblemDetail> {
        val rpc = error as? StatusRuntimeException ?: error.cause as? StatusRuntimeException
        val unavailable =
            rpc != null && rpc.status.code in
                setOf(
                    Status.Code.UNAVAILABLE,
                    Status.Code.DEADLINE_EXCEEDED,
                    Status.Code.RESOURCE_EXHAUSTED,
                    Status.Code.CANCELLED,
                    Status.Code.UNKNOWN,
                    Status.Code.NOT_FOUND,
                )
        if (!unavailable) {
            return problem(HttpStatus.INTERNAL_SERVER_ERROR, "sync-error", "Sync operation failed")
        }
        return if (method == HttpMethod.POST) {
            problem(
                HttpStatus.SERVICE_UNAVAILABLE,
                "sync-operation-unconfirmed",
                "Temporal could not confirm the operation; inspect /api/sync/current before retrying",
            )
        } else {
            problem(HttpStatus.SERVICE_UNAVAILABLE, "temporal-unavailable", "Temporal is temporarily unavailable")
        }
    }

    private fun problem(status: HttpStatus, type: String, detail: String): ResponseEntity<ProblemDetail> =
        ResponseEntity.status(status).body(
            ProblemDetail.forStatusAndDetail(status, detail).apply { this.type = URI("urn:media-library:$type") },
        )
}
