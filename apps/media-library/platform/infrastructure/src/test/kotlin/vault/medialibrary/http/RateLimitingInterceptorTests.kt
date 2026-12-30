package vault.medialibrary.http

import io.github.resilience4j.ratelimiter.RateLimiter
import io.github.resilience4j.ratelimiter.RateLimiterConfig
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.client.ClientHttpRequestExecution
import org.springframework.mock.http.client.MockClientHttpRequest
import org.springframework.mock.http.client.MockClientHttpResponse
import java.net.URI
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertFailsWith

internal class RateLimitingInterceptorTests {
    private class RateBudgetExhaustedException(message: String) : RuntimeException(message)

    private fun stubRequest(path: String) = MockClientHttpRequest(HttpMethod.GET, URI("https://unused.invalid$path"))
    private fun stubResponse() = MockClientHttpResponse(byteArrayOf(), HttpStatus.OK)

    @Test
    fun `spaces concurrent callers according to interval without serializing responses`() {
        val interval = Duration.ofMillis(30)
        val interceptor =
            RateLimitingInterceptor(
                limiter = RateLimiter.of(
                    "spacing-test",
                    RateLimiterConfig
                        .custom()
                        .limitForPeriod(1)
                        .limitRefreshPeriod(interval)
                        .timeoutDuration(Duration.ofSeconds(5))
                        .build(),
                ),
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
    fun `maps a denied permit to custom domain exception`() {
        val interceptor =
            RateLimitingInterceptor(
                limiter = RateLimiter.of(
                    "exhausted-test",
                    RateLimiterConfig
                        .custom()
                        .limitForPeriod(1)
                        .limitRefreshPeriod(Duration.ofSeconds(10))
                        .timeoutDuration(Duration.ZERO)
                        .build(),
                ),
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
        val registry = RateLimitingConfiguration().rateLimiterRegistry(meters)
        val limiter = registry.rateLimiter("metrics-test")
        val same = registry.rateLimiter("metrics-test")
        assertThat(same).isSameAs(limiter)
        assertThat(registry.rateLimiter("another")).isNotSameAs(limiter)

        val availablePermissions =
            meters.find("resilience4j.ratelimiter.available.permissions").tag("name", "metrics-test").gauge()
        val waitingThreads =
            meters.find("resilience4j.ratelimiter.waiting_threads").tag("name", "metrics-test").gauge()

        assertThat(availablePermissions).isNotNull
        assertThat(waitingThreads).isNotNull
    }
}
