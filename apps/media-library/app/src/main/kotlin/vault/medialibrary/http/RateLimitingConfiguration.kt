package vault.medialibrary.http

import io.github.resilience4j.micrometer.tagged.TaggedRateLimiterMetrics
import io.github.resilience4j.ratelimiter.RateLimiterRegistry
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration(proxyBeanMethods = false)
internal class RateLimitingConfiguration {
    @Bean
    fun rateLimiterRegistry(meters: MeterRegistry): RateLimiterRegistry =
        RateLimiterRegistry.ofDefaults().also { registry ->
            TaggedRateLimiterMetrics.ofRateLimiterRegistry(registry).bindTo(meters)
        }
}
