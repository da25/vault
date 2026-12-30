package vault.medialibrary.simkl.http

import io.github.resilience4j.ratelimiter.RateLimiterConfig
import io.github.resilience4j.ratelimiter.RateLimiterRegistry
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
import vault.medialibrary.http.RateLimitingInterceptor
import vault.medialibrary.simkl.SimklProperties
import vault.medialibrary.simkl.SimklRateLimitException
import vault.medialibrary.simkl.account.SimklUsersApi
import vault.medialibrary.simkl.catalog.SimklCatalogApi
import vault.medialibrary.simkl.catalog.SimklRedirectApi
import vault.medialibrary.simkl.sync.SimklSyncApi
import vault.medialibrary.simkl.sync.SimklWriteApi
import java.net.URI
import java.nio.charset.StandardCharsets

/** Authenticated calls share one request budget. Public movie requests carry no bearer token. */
@Configuration(proxyBeanMethods = false)
@ImportHttpServices(group = "simkl-authed", types = [SimklSyncApi::class, SimklWriteApi::class, SimklUsersApi::class])
@ImportHttpServices(group = "simkl-public", types = [SimklCatalogApi::class, SimklRedirectApi::class])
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
class SimklRequestInterceptor(settings: SimklProperties) : ClientHttpRequestInterceptor {
    private val userAgent = "${settings.appName}/${settings.appVersion}"

    private val parameters = mapOf(
        "client_id" to settings.clientId.trim(),
        "app-name" to settings.appName,
        "app-version" to settings.appVersion,
    ).mapValues { (_, value) -> UriUtils.encodeQueryParam(value, StandardCharsets.UTF_8) }

    override fun intercept(
        request: HttpRequest,
        body: ByteArray,
        execution: ClientHttpRequestExecution,
    ): ClientHttpResponse {
        val builder = UriComponentsBuilder.fromUri(request.uri)
        parameters.forEach { (key, value) -> builder.replaceQueryParam(key, value) }
        val enrichedUri = builder.build(true).toUri()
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
class SimklRequestPacing(
    settings: SimklProperties,
    registry: RateLimiterRegistry,
) : ClientHttpRequestInterceptor by RateLimitingInterceptor(
    limiter = registry.rateLimiter(
        "simkl-authed",
        RateLimiterConfig
            .custom()
            .limitForPeriod(1)
            .limitRefreshPeriod(settings.requestInterval)
            .timeoutDuration(settings.requestWaitTimeout)
            .build(),
    ),
    onRateLimited = { SimklRateLimitException("Simkl authenticated request budget is busy") },
)
