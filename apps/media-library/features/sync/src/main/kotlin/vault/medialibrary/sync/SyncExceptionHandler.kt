package vault.medialibrary.sync

import io.grpc.Status
import io.grpc.StatusRuntimeException
import io.temporal.api.errordetails.v1.NamespaceNotFoundFailure
import io.temporal.client.WorkflowNotFoundException
import io.temporal.client.WorkflowServiceException
import io.temporal.serviceclient.StatusUtils
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.ProblemDetail
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import vault.medialibrary.sync.SyncController
import java.net.URI
import java.util.concurrent.TimeoutException

private const val PROBLEM_TYPE_PREFIX = "urn:media-library:"
private const val PROBLEM_TEMPORAL_UNAVAILABLE = "temporal-unavailable"
private const val PROBLEM_SYNC_NOT_FOUND = "sync-not-found"
private const val PROBLEM_SYNC_ERROR = "sync-error"
private const val PROBLEM_SYNC_UNCONFIRMED = "sync-operation-unconfirmed"
private val UNAVAILABLE_GRPC_CODES =
    setOf(
        Status.Code.UNAVAILABLE,
        Status.Code.DEADLINE_EXCEEDED,
        Status.Code.RESOURCE_EXHAUSTED,
        Status.Code.CANCELLED,
        Status.Code.UNKNOWN,
        Status.Code.NOT_FOUND,
    )

@RestControllerAdvice(assignableTypes = [SyncController::class])
internal class SyncExceptionHandler {
    @ExceptionHandler(WorkflowNotFoundException::class)
    fun missing(error: WorkflowNotFoundException): ProblemDetail {
        val rpc = error.cause as? StatusRuntimeException
        if (rpc != null && StatusUtils.hasFailure(rpc, NamespaceNotFoundFailure::class.java)) {
            return problem(
                HttpStatus.SERVICE_UNAVAILABLE,
                PROBLEM_TEMPORAL_UNAVAILABLE,
                "The Temporal namespace is unavailable",
            )
        }
        return problem(HttpStatus.NOT_FOUND, PROBLEM_SYNC_NOT_FOUND, "No retained sync execution was found")
    }

    @ExceptionHandler(TimeoutException::class)
    fun timeout(): ProblemDetail = problem(
        HttpStatus.SERVICE_UNAVAILABLE,
        PROBLEM_TEMPORAL_UNAVAILABLE,
        "The sync result is temporarily unavailable",
    )

    @ExceptionHandler(WorkflowServiceException::class, StatusRuntimeException::class)
    fun failure(error: RuntimeException, method: HttpMethod): ProblemDetail {
        val rpc = error as? StatusRuntimeException ?: error.cause as? StatusRuntimeException
        val unavailable = rpc != null && rpc.status.code in UNAVAILABLE_GRPC_CODES
        if (!unavailable) {
            return problem(HttpStatus.INTERNAL_SERVER_ERROR, PROBLEM_SYNC_ERROR, "Sync operation failed")
        }
        return if (method == HttpMethod.POST) {
            problem(
                HttpStatus.SERVICE_UNAVAILABLE,
                PROBLEM_SYNC_UNCONFIRMED,
                "Temporal could not confirm the operation; inspect ${SyncController.PATH} before retrying",
            )
        } else {
            problem(HttpStatus.SERVICE_UNAVAILABLE, PROBLEM_TEMPORAL_UNAVAILABLE, "Temporal is temporarily unavailable")
        }
    }

    private fun problem(status: HttpStatus, type: String, detail: String): ProblemDetail =
        ProblemDetail.forStatusAndDetail(status, detail).apply { this.type = URI("$PROBLEM_TYPE_PREFIX$type") }
}
