package vault.medialibrary.operations

import io.github.oshai.kotlinlogging.withLoggingContext
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.MDC
import org.springframework.web.filter.OncePerRequestFilter
import java.util.UUID

private const val REQUEST_ID_ATTRIBUTE = "vault.requestId"

/** Use the server span for support diagnostics. Never echo an inbound request ID. */
internal class RequestDiagnosticsFilter(private val commit: String) : OncePerRequestFilter() {
    override fun shouldNotFilterAsyncDispatch(): Boolean = false

    override fun shouldNotFilterErrorDispatch(): Boolean = false

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val id = request.getAttribute(REQUEST_ID_ATTRIBUTE) as? String
            ?: MDC.get("spanId")
            ?: UUID.randomUUID().leastSignificantBits.toHexString()
        request.setAttribute(REQUEST_ID_ATTRIBUTE, id)
        response.setHeader("X-Request-ID", id)
        response.setHeader("X-Vault-Build", commit)
        withLoggingContext("requestId" to id) {
            filterChain.doFilter(request, response)
        }
    }
}
