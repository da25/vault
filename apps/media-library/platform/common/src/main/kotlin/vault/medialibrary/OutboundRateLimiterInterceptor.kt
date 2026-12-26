package vault.medialibrary

import io.github.resilience4j.micrometer.tagged.TaggedRateLimiterMetrics
import io.github.resilience4j.ratelimiter.RateLimiter
import io.github.resilience4j.ratelimiter.RateLimiterConfig
import io.github.resilience4j.ratelimiter.RateLimiterRegistry
import io.github.resilience4j.ratelimiter.RequestNotPermitted
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.springframework.http.HttpRequest
import org.springframework.http.client.ClientHttpRequestExecution
import org.springframework.http.client.ClientHttpRequestInterceptor
import org.springframework.http.client.ClientHttpResponse
import java.time.Duration

/**
 * Shared outbound Resilience4j rate limiter interceptor exported to Micrometer.
 */
class OutboundRateLimiterInterceptor(
    name: String,
    interval: Duration,
    waitTimeout: Duration,
    meters: MeterRegistry = SimpleMeterRegistry(),
    private val onRateLimited: () -> RuntimeException,
) : ClientHttpRequestInterceptor {
    private val limiter: RateLimiter =
        RateLimiterRegistry
            .of(
                RateLimiterConfig
                    .custom()
                    .limitRefreshPeriod(interval)
                    .limitForPeriod(1)
                    .timeoutDuration(waitTimeout)
                    .build(),
            ).also { registry ->
                TaggedRateLimiterMetrics.ofRateLimiterRegistry(registry).bindTo(meters)
            }.rateLimiter(name)

    override fun intercept(
        request: HttpRequest,
        body: ByteArray,
        execution: ClientHttpRequestExecution,
    ): ClientHttpResponse {
        try {
            RateLimiter.waitForPermission(limiter)
        } catch (_: RequestNotPermitted) {
            throw onRateLimited()
        }
        return execution.execute(request, body)
    }
}
