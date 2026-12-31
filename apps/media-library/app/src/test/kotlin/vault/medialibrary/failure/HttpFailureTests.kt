package vault.medialibrary.failure

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration

internal class HttpFailureTests {
    @Test
    fun `only model clients opt in to retrying HTTP conflicts`() {
        val error = IllegalStateException("private")
        val delay = Duration.ofSeconds(5)
        val type = error.javaClass.simpleName
        for (status in listOf(400, 401, 403, 404, 409)) {
            val category = if (status == 401 || status == 403) {
                FailureCategory.AUTH_FAILED
            } else {
                FailureCategory.INVALID_REQUEST
            }
            assertThat(classifyHttpFailure(error, status, delay))
                .isEqualTo(FailureClassification.NonRetryable(type, category, status))
        }
        for (status in listOf(408, 409, 429, 500, 503)) {
            val category = if (status == 429) {
                FailureCategory.RATE_LIMITED
            } else {
                FailureCategory.UPSTREAM_UNAVAILABLE
            }
            assertThat(classifyHttpFailure(error, status, delay, retryConflict = true))
                .isEqualTo(FailureClassification.Retryable(type, delay, category, status))
        }
    }
}
