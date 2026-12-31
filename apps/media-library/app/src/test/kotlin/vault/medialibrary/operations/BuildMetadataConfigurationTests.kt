package vault.medialibrary.operations

import io.github.oshai.kotlinlogging.withLoggingContext
import jakarta.servlet.DispatcherType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.slf4j.MDC
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse

internal class BuildMetadataConfigurationTests {
    @Test
    fun `normalizeBuildSha accepts dev and valid hex commits and rejects malformed values`() {
        assertThat(normalizeBuildSha("dev")).isEqualTo("dev")
        assertThat(normalizeBuildSha("a1b2c3d")).isEqualTo("a1b2c3d")
        assertThat(normalizeBuildSha("  0123456789abcdef0123456789abcdef01234567  "))
            .isEqualTo("0123456789abcdef0123456789abcdef01234567")
        assertThat(normalizeBuildSha("")).isEqualTo("dev")
        assertThat(normalizeBuildSha("not a sha\r\nX-Injected: 1")).isEqualTo("dev")
        assertThat(normalizeBuildSha("123456")).isEqualTo("dev")
    }

    @Test
    fun `diagnostics retain the server span across dispatches and restore the logging context`() {
        val filter = RequestDiagnosticsFilter("c99367b123456789")
        val request = MockHttpServletRequest().apply { addHeader("X-Request-ID", "caller") }
        val span = "0123456789abcdef"
        withLoggingContext("requestId" to "outer") {
            for (dispatch in listOf(DispatcherType.REQUEST, DispatcherType.ASYNC, DispatcherType.ERROR)) {
                request.dispatcherType = dispatch
                val response = MockHttpServletResponse()
                val currentSpan = if (dispatch == DispatcherType.REQUEST) {
                    span
                } else {
                    "aaaaaaaaaaaaaaaa"
                }
                withLoggingContext("spanId" to currentSpan) {
                    filter.doFilter(request, response) { _, _ ->
                        assertThat(MDC.get("requestId")).isEqualTo(span)
                    }
                }
                assertThat(response.getHeader("X-Vault-Build")).isEqualTo("c99367b123456789")
                assertThat(response.getHeader("X-Request-ID")).isEqualTo(span)
                assertThat(MDC.get("requestId")).isEqualTo("outer")
            }
        }
    }
}
