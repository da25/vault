package vault.medialibrary.web

import com.google.protobuf.Any
import io.grpc.Status
import io.grpc.protobuf.StatusProto
import io.temporal.api.common.v1.WorkflowExecution
import io.temporal.api.errordetails.v1.NamespaceNotFoundFailure
import io.temporal.client.WorkflowNotFoundException
import io.temporal.client.WorkflowServiceException
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import com.google.rpc.Status as RpcStatus

internal class SyncExceptionHandlerTests {
    private val handler = SyncExceptionHandler()
    private val execution =
        WorkflowExecution
            .newBuilder()
            .setWorkflowId("synthetic-test")
            .build()

    @Test
    fun `RPC errors are sanitized and start failures explicitly remain unconfirmed`() {
        for (status in listOf(Status.UNAVAILABLE, Status.DEADLINE_EXCEEDED, Status.RESOURCE_EXHAUSTED)) {
            val error =
                WorkflowServiceException(
                    execution,
                    "SyncWorkflow",
                    status.withDescription("PRIVATE_RPC_DETAIL").asRuntimeException(),
                )
            val start = handler.failure(error, HttpMethod.POST)
            assertThat(start.statusCode).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
            assertThat(
                start.body!!
                    .type
                    .toString(),
            ).isEqualTo("urn:media-library:sync-operation-unconfirmed")
            assertThat(
                start.body
                    .toString()
                    .contains("PRIVATE_RPC_DETAIL"),
            ).isFalse()
            assertThat(handler.failure(error, HttpMethod.GET).statusCode).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
        }
        assertThat(
            handler
                .failure(
                    WorkflowServiceException(execution, "SyncWorkflow", Status.INVALID_ARGUMENT.asRuntimeException()),
                    HttpMethod.POST,
                ).statusCode,
        ).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR)
        assertThat(handler.active().statusCode).isEqualTo(HttpStatus.CONFLICT)
    }

    @Test
    fun `missing execution is distinct from a missing configured namespace`() {
        assertThat(
            handler
                .missing(
                    WorkflowNotFoundException(execution, "SyncWorkflow", Status.NOT_FOUND.asRuntimeException()),
                ).statusCode,
        ).isEqualTo(HttpStatus.NOT_FOUND)
        val rpc =
            StatusProto.toStatusRuntimeException(
                RpcStatus
                    .newBuilder()
                    .setCode(
                        Status.Code.NOT_FOUND
                            .value(),
                    ).addDetails(
                        Any.pack(
                            NamespaceNotFoundFailure
                                .newBuilder()
                                .setNamespace("synthetic-missing")
                                .build(),
                        ),
                    ).build(),
            )
        assertThat(
            handler.missing(WorkflowNotFoundException(execution, "SyncWorkflow", rpc)).statusCode,
        ).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
    }
}
