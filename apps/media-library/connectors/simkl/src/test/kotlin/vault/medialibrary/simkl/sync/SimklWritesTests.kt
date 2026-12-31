package vault.medialibrary.simkl.sync
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.web.client.HttpClientErrorException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import vault.medialibrary.simkl.SimklProperties
import vault.medialibrary.simkl.SimklRateLimitException
import vault.medialibrary.simkl.SimklUpstreamException
import java.nio.charset.StandardCharsets
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

internal class SimklWritesTests {
    private val creds = SimklCredentials("test-token")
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
                override fun addToList(authorization: String, request: SimklAddToListRequest): JsonNode? =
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
    fun `400 RATE_LIMIT communicates a 20-second account cooldown`() {
        var calls = 0
        val syncApi =
            object : StubSyncApi() {
                override fun addToHistory(authorization: String, request: SimklHistoryRequest): JsonNode? {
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
    }

    @Test
    fun `successful HTTP responses must acknowledge the requested movie`() {
        val mapper = JsonMapper.builder().build()
        var body = "{}"
        val api = object : StubSyncApi() {
            override fun addToList(authorization: String, request: SimklAddToListRequest) = mapper.readTree(body)
            override fun addToHistory(authorization: String, request: SimklHistoryRequest) = mapper.readTree(body)
            override fun removeFromHistory(authorization: String, request: SimklHistoryRequest) = mapper.readTree(body)
        }
        val client = SimklWrites(api, fastSettings, Clock.systemUTC())
        val ids = SimklMovieIds(simklId = 1)
        val now = OffsetDateTime.now()
        for (invalid in listOf(
            "{}",
            """{"added":{"movies":1},"not_found":{"movies":[{}]}}""",
            """{"added":{"movies":0},"not_found":{"movies":[]}}""",
        )) {
            body = invalid
            assertThatThrownBy { client.markMovieWatched(creds, ids, now) }
                .isInstanceOf(SimklUpstreamException::class.java)
        }
        body = """{"added":{"movies":[{"to":"completed"}]},"not_found":{"movies":[]}}"""
        assertThatThrownBy { client.addMovieToWatchlist(creds, ids) }.isInstanceOf(SimklUpstreamException::class.java)
        body = """{"added":{"movies":[{"to":"plantowatch"}]},"not_found":{"movies":[]}}"""
        client.addMovieToWatchlist(creds, ids)
        body = """{"added":{"movies":1},"not_found":{"movies":[]}}"""
        client.markMovieWatched(creds, ids, now)
        body = """{"deleted":{"movies":1},"not_found":{"movies":[]}}"""
        client.removeMovieFromLists(creds, ids)
    }

    private open class StubSyncApi : SimklWriteApi {
        override fun addToList(authorization: String, request: SimklAddToListRequest): JsonNode? = null

        override fun addToHistory(authorization: String, request: SimklHistoryRequest): JsonNode? = null

        override fun removeFromHistory(authorization: String, request: SimklHistoryRequest): JsonNode? = null

        override fun checkin(authorization: String, request: SimklCheckinRequest): String? = null
    }
}
