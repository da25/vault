package vault.medialibrary.simkl

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.client.HttpClientErrorException
import java.nio.charset.StandardCharsets
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

internal class SimklClientWriteTests {
    private val creds =
        SimklCredentials(
            accessToken = "test-token",
            simklAccountId = "acct-1",
        )
    private val fastSettings =
        SimklSettings(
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
        val client = SimklClient(StubUsersApi(), syncApi, StubCatalogApi(), fastSettings)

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
        val client = SimklClient(StubUsersApi(), syncApi, StubCatalogApi(), fastSettings, fixedClock)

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

    private class StubUsersApi : SimklUsersApi {
        override fun settings(authorization: String): SimklUserSettingsDto? = null
    }

    private class StubCatalogApi : SimklCatalogApi {
        override fun movie(id: Long): SimklMovieDetailDto? = null

        override fun redirectByTmdb(tmdb: Long): ResponseEntity<Void> = ResponseEntity.notFound().build()

        override fun redirectByImdb(imdb: String): ResponseEntity<Void> = ResponseEntity.notFound().build()
    }

    private open class StubSyncApi : SimklSyncApi {
        override fun activities(authorization: String): SimklActivitiesDto? = null

        override fun allMovies(authorization: String, dateFrom: String?): SimklAllMoviesDto? = null

        override fun allMovieIds(authorization: String): SimklMovieIdsDto? = null

        override fun addToList(authorization: String, request: SimklAddToListRequest): String? = "{}"

        override fun addToHistory(authorization: String, request: SimklHistoryRequest): String? = "{}"

        override fun removeFromHistory(authorization: String, request: SimklHistoryRequest): String? = "{}"

        override fun checkin(authorization: String, request: SimklCheckinRequest): String? = "{}"
    }
}
