package vault.medialibrary.provider.realdebrid

import io.github.resilience4j.micrometer.tagged.TaggedRateLimiterMetrics
import io.github.resilience4j.ratelimiter.RateLimiter
import io.github.resilience4j.ratelimiter.RateLimiterConfig
import io.github.resilience4j.ratelimiter.RateLimiterRegistry
import io.github.resilience4j.ratelimiter.RequestNotPermitted
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpRequest
import org.springframework.http.client.ClientHttpRequestExecution
import org.springframework.http.client.ClientHttpRequestInterceptor
import org.springframework.http.client.ClientHttpResponse
import org.springframework.stereotype.Component

/** Outbound Real-Debrid rate limiter backed by Resilience4j and exported to Micrometer. */
@Component
class RealDebridRequestPacing
@Autowired
constructor(
    settings: RealDebridSettings,
    meters: MeterRegistry,
) : ClientHttpRequestInterceptor {
    constructor(settings: RealDebridSettings) : this(settings, SimpleMeterRegistry())

    private val limiter: RateLimiter =
        RateLimiterRegistry
            .of(
                RateLimiterConfig
                    .custom()
                    .limitRefreshPeriod(settings.requestInterval)
                    .limitForPeriod(1)
                    .timeoutDuration(settings.requestWaitTimeout)
                    .build(),
            ).also { registry ->
                TaggedRateLimiterMetrics.ofRateLimiterRegistry(registry).bindTo(meters)
            }.rateLimiter("real-debrid")

    override fun intercept(
        request: HttpRequest,
        body: ByteArray,
        execution: ClientHttpRequestExecution,
    ): ClientHttpResponse {
        try {
            RateLimiter.waitForPermission(limiter)
        } catch (_: RequestNotPermitted) {
            throw RealDebridFailure("Real-Debrid request budget is busy")
        }
        return execution.execute(request, body)
    }
}
