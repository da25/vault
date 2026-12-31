package vault.medialibrary.http

import io.github.resilience4j.ratelimiter.RateLimiter
import org.springframework.http.HttpRequest
import org.springframework.http.client.ClientHttpRequestExecution
import org.springframework.http.client.ClientHttpRequestInterceptor
import org.springframework.http.client.ClientHttpResponse

class RateLimitingInterceptor(
    private val limiter: RateLimiter,
    private val onRateLimited: () -> RuntimeException,
) : ClientHttpRequestInterceptor {
    override fun intercept(
        request: HttpRequest,
        body: ByteArray,
        execution: ClientHttpRequestExecution,
    ): ClientHttpResponse {
        if (!limiter.acquirePermission()) {
            throw onRateLimited()
        }
        return execution.execute(request, body)
    }
}
