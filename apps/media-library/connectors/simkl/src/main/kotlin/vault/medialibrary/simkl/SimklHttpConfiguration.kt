package vault.medialibrary.simkl

import io.github.resilience4j.micrometer.tagged.TaggedRateLimiterMetrics
import io.github.resilience4j.ratelimiter.RateLimiter
import io.github.resilience4j.ratelimiter.RateLimiterConfig
import io.github.resilience4j.ratelimiter.RateLimiterRegistry
import io.github.resilience4j.ratelimiter.RequestNotPermitted
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpRequest
import org.springframework.http.client.ClientHttpRequestExecution
import org.springframework.http.client.ClientHttpRequestInterceptor
import org.springframework.http.client.ClientHttpResponse
import org.springframework.http.client.support.HttpRequestWrapper
import org.springframework.stereotype.Component
import org.springframework.web.client.support.RestClientHttpServiceGroupConfigurer
import org.springframework.web.service.registry.ImportHttpServices
import org.springframework.web.util.UriComponentsBuilder
import org.springframework.web.util.UriUtils
import java.net.URI
import java.nio.charset.StandardCharsets

/**
 * Configures Spring Boot 4.2 HTTP service groups for Simkl:
 * - `simkl-authed`: citizenship metadata + Resilience4j 10 GET/s pacing
 * - `simkl-public`: citizenship metadata only (no `Authorization`, uncapped Cloudflare edge cache)
 */
@Configuration(proxyBeanMethods = false)
@ImportHttpServices(group = "simkl-authed", types = [SimklSyncApi::class, SimklUsersApi::class])
@ImportHttpServices(group = "simkl-public", types = [SimklCatalogApi::class])
class SimklHttpConfiguration {
    @Bean
    fun simklAuthedHttpGroup(
        interceptor: SimklRequestInterceptor,
        pacing: SimklRequestPacing,
    ): RestClientHttpServiceGroupConfigurer = RestClientHttpServiceGroupConfigurer { groups ->
        groups.filterByName("simkl-authed").forEachClient { _, builder ->
            builder.requestInterceptor(interceptor)
            builder.requestInterceptor(pacing)
        }
    }

    @Bean
    fun simklPublicHttpGroup(interceptor: SimklRequestInterceptor): RestClientHttpServiceGroupConfigurer =
        RestClientHttpServiceGroupConfigurer { groups ->
            groups.filterByName("simkl-public").forEachClient { _, builder ->
                builder.requestInterceptor(interceptor)
            }
        }
}

/** Appends Simkl's required `client_id`, `app-name`, `app-version`, and `User-Agent` to every request. */
@Component
class SimklRequestInterceptor(private val settings: SimklSettings) : ClientHttpRequestInterceptor {
    private val userAgent = "${settings.appName}/${settings.appVersion}"

    override fun intercept(
        request: HttpRequest,
        body: ByteArray,
        execution: ClientHttpRequestExecution,
    ): ClientHttpResponse {
        val enrichedUri =
            UriComponentsBuilder
                .fromUri(request.uri)
                .replaceQueryParam(
                    "client_id",
                    UriUtils.encodeQueryParam(settings.clientId.trim(), StandardCharsets.UTF_8),
                ).replaceQueryParam("app-name", UriUtils.encodeQueryParam(settings.appName, StandardCharsets.UTF_8))
                .replaceQueryParam(
                    "app-version",
                    UriUtils.encodeQueryParam(settings.appVersion, StandardCharsets.UTF_8),
                ).build(true)
                .toUri()
        val wrapped =
            object : HttpRequestWrapper(request) {
                override fun getURI(): URI = enrichedUri
            }
        wrapped.headers.set(HttpHeaders.USER_AGENT, userAgent)
        return execution.execute(wrapped, body)
    }
}

/** Outbound Resilience4j rate limiter for `simkl-authed`, exported to Micrometer. */
@Component
class SimklRequestPacing
@Autowired
constructor(
    settings: SimklSettings,
    meters: MeterRegistry,
) : ClientHttpRequestInterceptor {
    constructor(settings: SimklSettings) : this(settings, SimpleMeterRegistry())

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
            }.rateLimiter("simkl-authed")

    override fun intercept(
        request: HttpRequest,
        body: ByteArray,
        execution: ClientHttpRequestExecution,
    ): ClientHttpResponse {
        try {
            RateLimiter.waitForPermission(limiter)
        } catch (_: RequestNotPermitted) {
            throw SimklRateLimitException("Simkl authenticated request budget is busy")
        }
        return execution.execute(request, body)
    }
}
