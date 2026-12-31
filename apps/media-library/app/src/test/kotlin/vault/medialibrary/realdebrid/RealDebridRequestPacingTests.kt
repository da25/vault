package vault.medialibrary.realdebrid

import io.github.resilience4j.ratelimiter.RateLimiterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.client.ClientHttpRequestExecution
import org.springframework.mock.http.client.MockClientHttpRequest
import org.springframework.mock.http.client.MockClientHttpResponse
import vault.medialibrary.realdebrid.client.RealDebridProperties
import vault.medialibrary.realdebrid.client.RealDebridRequestPacing
import java.net.URI
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal class RealDebridRequestPacingTests {
    @Test
    fun `concurrent REST and OAuth callers share request spacing without serializing responses`() {
        val interval = Duration.ofMillis(30)
        val pacing =
            RealDebridRequestPacing(
                RealDebridProperties("synthetic", URI("https://unused.invalid/"), interval, Duration.ofSeconds(5)),
                RateLimiterRegistry.ofDefaults(),
            )
        val starts = CopyOnWriteArrayList<Long>()
        val entered = CountDownLatch(4)
        val execution =
            ClientHttpRequestExecution { _, _ ->
                starts.add(System.nanoTime())
                entered.countDown()
                // All four requests must be admitted before any response finishes.
                check(entered.await(5, TimeUnit.SECONDS))
                MockClientHttpResponse(byteArrayOf(), HttpStatus.OK)
            }
        Executors.newVirtualThreadPerTaskExecutor().use { executor ->
            val requests = listOf("/rest/torrents", "/oauth/token", "/rest/user", "/rest/torrents/info/id")
            val futures =
                requests.map { path ->
                    executor.submit {
                        pacing
                            .intercept(
                                MockClientHttpRequest(HttpMethod.GET, URI("https://unused.invalid$path")),
                                byteArrayOf(),
                                execution,
                            ).close()
                    }
                }
            futures.forEach { it.get() }
        }
        val ordered = starts.sorted()
        // Four requests at 1 permit per 30ms must span at least two full refresh periods even on a cycle boundary.
        assertThat(ordered.last() - ordered.first()).isGreaterThanOrEqualTo(Duration.ofMillis(55).toNanos())
    }
}
