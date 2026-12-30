package vault.medialibrary.simkl.sync
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.client.HttpClientErrorException
import vault.medialibrary.simkl.SimklProperties
import vault.medialibrary.simkl.SimklRateLimitException
import java.nio.charset.StandardCharsets
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

internal class SimklWritesTests {
    private val creds =
        SimklCredentials(
            accessToken = "test-token",

        )
    private val fastSettings =
        SimklProperties(
            clientId = "test-client",
            requestInterval = Duration.ofMillis(1),
            writeInterval = Duration.ofMillis(1),
            writeLockoutDuration = Duration.ofSeconds(20),
        )

    @Test
    fun `403 forbidden maps to SimklInsufficientScopeException for graceful reconnect`() {
        val syncApi =
            object : StubSyncApi() {
                override fun addToList(authorization: String, request: SimklAddToListRequest): String? =
                    throw HttpClientErrorException.create(
                        HttpStatus.FORBIDDEN,
                        "Forbidden",
                        HttpHeaders.EMPTY,
                        """{"error":"insufficient_scope"}""".toByteArray(StandardCharsets.UTF_8),
                        StandardCharsets.UTF_8,
                    )
            }
        val client = SimklWrites(syncApi, fastSettings, Clock.systemUTC())

        assertThatThrownBy { client.addMovieToWatchlist(creds, SimklMovieIds(simklId = 369892)) }
            .isInstanceOf(SimklInsufficientScopeException::class.java)
            .hasMessageContaining("Reconnect Simkl")
    }

    @Test
    fun `400 RATE_LIMIT activates 20-second write lockout without calling upstream again`() {
        var calls = 0
        val syncApi =
            object : StubSyncApi() {
                override fun addToHistory(authorization: String, request: SimklHistoryRequest): String? {
                    calls += 1
                    throw HttpClientErrorException.create(
                        HttpStatus.BAD_REQUEST,
                        "Bad Request",
                        HttpHeaders.EMPTY,
                        """{"error":"RATE_LIMIT"}""".toByteArray(StandardCharsets.UTF_8),
                        StandardCharsets.UTF_8,
                    )
                }
            }
        val fixedClock = Clock.fixed(Instant.parse("2026-12-29T12:00:00Z"), ZoneOffset.UTC)
        val client = SimklWrites(syncApi, fastSettings, fixedClock)

        assertThatThrownBy {
            client.markMovieWatched(creds, SimklMovieIds(simklId = 369892), OffsetDateTime.now(fixedClock))
        }.isInstanceOf(SimklRateLimitException::class.java)
        assertThat(calls).isEqualTo(1)

        // Second write within the 20s lockout window fails fast locally without hitting Simkl.
        assertThatThrownBy {
            client.markMovieWatched(creds, SimklMovieIds(simklId = 369892), OffsetDateTime.now(fixedClock))
        }.isInstanceOf(SimklRateLimitException::class.java)
        assertThat(calls).isEqualTo(1)
    }

    private open class StubSyncApi : SimklWriteApi {
        override fun addToList(authorization: String, request: SimklAddToListRequest): String? = "{}"

        override fun addToHistory(authorization: String, request: SimklHistoryRequest): String? = "{}"

        override fun removeFromHistory(authorization: String, request: SimklHistoryRequest): String? = "{}"

        override fun checkin(authorization: String, request: SimklCheckinRequest): String? = "{}"
    }
}
