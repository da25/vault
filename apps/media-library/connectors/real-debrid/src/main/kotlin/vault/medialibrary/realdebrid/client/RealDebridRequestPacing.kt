package vault.medialibrary.realdebrid.client

import io.github.resilience4j.ratelimiter.RateLimiterConfig
import io.github.resilience4j.ratelimiter.RateLimiterRegistry
import org.springframework.http.client.ClientHttpRequestInterceptor
import org.springframework.stereotype.Component
import vault.medialibrary.http.RateLimitingInterceptor

/** Outbound Real-Debrid rate limiter backed by Resilience4j and exported to Micrometer. */
@Component
class RealDebridRequestPacing(
    settings: RealDebridProperties,
    registry: RateLimiterRegistry,
) : ClientHttpRequestInterceptor by RateLimitingInterceptor(
    limiter = registry.rateLimiter(
        "real-debrid",
        RateLimiterConfig
            .custom()
            .limitForPeriod(1)
            .limitRefreshPeriod(settings.requestInterval)
            .timeoutDuration(settings.requestWaitTimeout)
            .build(),
    ),
    onRateLimited = { RealDebridException("Real-Debrid request budget is busy", retryable = true) },
)
