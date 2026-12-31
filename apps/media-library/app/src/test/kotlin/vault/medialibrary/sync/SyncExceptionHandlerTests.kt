package vault.medialibrary.sync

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
import vault.medialibrary.sync.api.SyncExceptionHandler
import vault.medialibrary.sync.workflows.ConnectionSyncWorkflow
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
                    "ConnectionSyncWorkflow",
                    status.withDescription("PRIVATE_RPC_DETAIL").asRuntimeException(),
                )
            val start = handler.failure(error, HttpMethod.POST)
            assertThat(start.status).isEqualTo(503)
            assertThat(start.type.toString()).isEqualTo("urn:media-library:sync-operation-unconfirmed")
            assertThat(start.toString().contains("PRIVATE_RPC_DETAIL")).isFalse()
            assertThat(handler.failure(error, HttpMethod.GET).status).isEqualTo(503)
        }
        assertThat(
            handler
                .failure(
                    WorkflowServiceException(
                        execution,
                        "ConnectionSyncWorkflow",
                        Status.INVALID_ARGUMENT.asRuntimeException(),
                    ),
                    HttpMethod.POST,
                ).status,
        ).isEqualTo(500)
    }

    @Test
    fun `missing execution is distinct from a missing configured namespace`() {
        assertThat(
            handler
                .missing(
                    WorkflowNotFoundException(
                        execution,
                        "ConnectionSyncWorkflow",
                        Status.NOT_FOUND.asRuntimeException(),
                    ),
                ).status,
        ).isEqualTo(404)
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
            handler.missing(WorkflowNotFoundException(execution, "ConnectionSyncWorkflow", rpc)).status,
        ).isEqualTo(503)
    }
}
