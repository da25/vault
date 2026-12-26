package vault.medialibrary

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpRequest
import org.springframework.http.HttpStatus
import org.springframework.http.HttpStatusCode
import org.springframework.http.client.ClientHttpRequestExecution
import org.springframework.http.client.ClientHttpResponse
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.URI
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertFailsWith

internal class OutboundRateLimiterInterceptorTests {
    private class RateBudgetExhaustedException(message: String) : RuntimeException(message)

    private fun stubRequest(path: String): HttpRequest = object : HttpRequest {
        private val headers = HttpHeaders()
        override fun getMethod(): HttpMethod = HttpMethod.GET
        override fun getURI(): URI = URI("https://unused.invalid$path")
        override fun getAttributes(): MutableMap<String, Any> = mutableMapOf()
        override fun getHeaders(): HttpHeaders = headers
    }

    private fun stubResponse(): ClientHttpResponse = object : ClientHttpResponse {
        override fun getStatusCode(): HttpStatusCode = HttpStatus.OK
        override fun getStatusText(): String = "OK"
        override fun close() = Unit
        override fun getBody(): InputStream = ByteArrayInputStream(byteArrayOf())
        override fun getHeaders(): HttpHeaders = HttpHeaders.EMPTY
    }

    @Test
    fun `spaces concurrent callers according to interval without serializing responses`() {
        val interval = Duration.ofMillis(30)
        val interceptor =
            OutboundRateLimiterInterceptor(
                name = "spacing-test",
                interval = interval,
                waitTimeout = Duration.ofSeconds(5),
                onRateLimited = { RateBudgetExhaustedException("busy") },
            )
        val starts = CopyOnWriteArrayList<Long>()
        val entered = CountDownLatch(4)
        val execution =
            ClientHttpRequestExecution { _, _ ->
                starts.add(System.nanoTime())
                entered.countDown()
                check(entered.await(5, TimeUnit.SECONDS))
                stubResponse()
            }
        Executors.newVirtualThreadPerTaskExecutor().use { executor ->
            val futures =
                (1..4).map { idx ->
                    executor.submit {
                        interceptor.intercept(stubRequest("/item/$idx"), byteArrayOf(), execution).close()
                    }
                }
            futures.forEach { it.get() }
        }
        val ordered = starts.sorted()
        assertThat(ordered.last() - ordered.first()).isGreaterThanOrEqualTo(Duration.ofMillis(55).toNanos())
    }

    @Test
    fun `maps RequestNotPermitted to custom domain exception`() {
        val interceptor =
            OutboundRateLimiterInterceptor(
                name = "exhausted-test",
                interval = Duration.ofSeconds(10),
                waitTimeout = Duration.ZERO,
                onRateLimited = { RateBudgetExhaustedException("rate budget busy") },
            )
        val execution = ClientHttpRequestExecution { _, _ -> stubResponse() }

        interceptor.intercept(stubRequest("/first"), byteArrayOf(), execution).close()
        val thrown =
            assertFailsWith<RateBudgetExhaustedException> {
                interceptor.intercept(stubRequest("/second"), byteArrayOf(), execution)
            }
        assertThat(thrown.message).isEqualTo("rate budget busy")
    }

    @Test
    fun `registers Micrometer meters tagged with limiter name`() {
        val meters = SimpleMeterRegistry()
        OutboundRateLimiterInterceptor(
            name = "metrics-test",
            interval = Duration.ofMillis(100),
            waitTimeout = Duration.ofSeconds(1),
            meters = meters,
            onRateLimited = { RateBudgetExhaustedException("busy") },
        )

        val availablePermissions =
            meters.find("resilience4j.ratelimiter.available.permissions").tag("name", "metrics-test").gauge()
        val waitingThreads =
            meters.find("resilience4j.ratelimiter.waiting_threads").tag("name", "metrics-test").gauge()

        assertThat(availablePermissions).isNotNull
        assertThat(waitingThreads).isNotNull
    }
}
