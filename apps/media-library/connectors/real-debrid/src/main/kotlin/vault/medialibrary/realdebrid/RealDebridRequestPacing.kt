package vault.medialibrary.realdebrid

import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpRequest
import org.springframework.http.client.ClientHttpRequestExecution
import org.springframework.http.client.ClientHttpRequestInterceptor
import org.springframework.http.client.ClientHttpResponse
import org.springframework.stereotype.Component
import vault.medialibrary.OutboundRateLimiterInterceptor

/** Outbound Real-Debrid rate limiter backed by Resilience4j and exported to Micrometer. */
@Component
class RealDebridRequestPacing
@Autowired
constructor(
    settings: RealDebridSettings,
    meters: MeterRegistry,
) : ClientHttpRequestInterceptor {
    constructor(settings: RealDebridSettings) : this(settings, SimpleMeterRegistry())

    private val delegate =
        OutboundRateLimiterInterceptor(
            name = "real-debrid",
            interval = settings.requestInterval,
            waitTimeout = settings.requestWaitTimeout,
            meters = meters,
            onRateLimited = { RealDebridFailure("Real-Debrid request budget is busy") },
        )

    override fun intercept(
        request: HttpRequest,
        body: ByteArray,
        execution: ClientHttpRequestExecution,
    ): ClientHttpResponse = delegate.intercept(request, body, execution)
}
