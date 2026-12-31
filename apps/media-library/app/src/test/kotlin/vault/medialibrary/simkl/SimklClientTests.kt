package vault.medialibrary.simkl

import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.absent
import com.github.tomakehurst.wiremock.client.WireMock.equalTo
import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.okJson
import com.github.tomakehurst.wiremock.client.WireMock.unauthorized
import com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo
import com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig
import io.github.resilience4j.ratelimiter.RateLimiterRegistry
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.http.HttpHeaders
import org.springframework.web.client.RestClient
import org.springframework.web.client.support.RestClientAdapter
import org.springframework.web.service.invoker.HttpServiceProxyFactory
import vault.medialibrary.simkl.catalog.SimklCatalogApi
import vault.medialibrary.simkl.catalog.SimklCatalogClient
import vault.medialibrary.simkl.http.SimklRequestInterceptor
import vault.medialibrary.simkl.http.SimklRequestPacing
import vault.medialibrary.simkl.sync.SimklCredentials
import vault.medialibrary.simkl.sync.SimklMovieStatus
import vault.medialibrary.simkl.sync.SimklSyncApi
import vault.medialibrary.simkl.sync.SimklSyncClient
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SimklClientTests {
    // New York midnight on the 25-hour daylight saving transition day.
    private val clock = Clock.fixed(Instant.parse("2026-11-01T04:00:00Z"), ZoneOffset.UTC)
    private val emptyActivities = """
        {"all":null,"movies":{"all":null,"plantowatch":null,"completed":null,"dropped":null,"removed_from_list":null}}
    """.trimIndent()
    private lateinit var server: WireMockServer
    private lateinit var client: SimklSyncClient
    private lateinit var catalog: SimklCatalogClient

    @BeforeEach
    fun setUp() {
        server = WireMockServer(wireMockConfig().dynamicPort())
        server.start()

        val settings =
            SimklProperties(
                clientId = "test-client-id",
                appName = "vault-test",
                appVersion = "2.0",
            )
        val interceptor = SimklRequestInterceptor(settings)
        val pacing = SimklRequestPacing(settings, RateLimiterRegistry.ofDefaults())

        val authedFactory =
            HttpServiceProxyFactory
                .builderFor(
                    RestClientAdapter.create(
                        RestClient
                            .builder()
                            .baseUrl(server.baseUrl())
                            .requestInterceptor(interceptor)
                            .requestInterceptor(pacing)
                            .build(),
                    ),
                ).build()
        val publicFactory =
            HttpServiceProxyFactory
                .builderFor(
                    RestClientAdapter.create(
                        RestClient
                            .builder()
                            .baseUrl(server.baseUrl())
                            .requestInterceptor(interceptor)
                            .build(),
                    ),
                ).build()

        client = SimklSyncClient(authedFactory.createClient(SimklSyncApi::class.java), clock)
        catalog = SimklCatalogClient(publicFactory.createClient(SimklCatalogApi::class.java), clock)
    }

    @AfterEach
    fun tearDown() {
        server.stop()
    }

    @Test
    fun `a movie response cannot lend a different Simkl identity to the requested movie`() {
        server.stubFor(
            get(urlPathEqualTo("/movies/12345")).willReturn(okJson("""{"ids":{"simkl":54321}}""")),
        )
        assertFailsWith<SimklUpstreamException> { catalog.fetchMovieDetail(12345L) }
    }

    @Test
    fun `fetchMovieDetail omits Authorization and parses full canonical metadata`() {
        server.stubFor(
            get(urlPathEqualTo("/movies/12345"))
                .withQueryParam("client_id", equalTo("test-client-id"))
                .withQueryParam("app-name", equalTo("vault-test"))
                .withQueryParam("app-version", equalTo("2.0"))
                .withHeader(HttpHeaders.USER_AGENT, equalTo("vault-test/2.0"))
                .willReturn(
                    okJson(
                        """
                        {
                          "ids": { "simkl": 12345, "slug": "the-holdovers", "imdb": "tt14849194", "tmdb": "840430" },
                          "fanart": "abc/fan",
                          "logo": "abc/logo",
                          "released": "2023-10-27",
                          "runtime": 133,
                          "overview": "A cranky history teacher remains on campus.",
                          "original_language": "en",
                          "country": "US",
                          "certification": "R",
                          "trailers": [ { "youtube": "AhKLpJmHhIg", "type": "trailer" } ],
                          "genres": ["Comedy", "Drama"],
                          "director": "Alexander Payne"
                        }
                        """.trimIndent(),
                    ),
                ),
        )

        val detail = catalog.fetchMovieDetail(12345L)
        assertNotNull(detail)
        assertEquals("the-holdovers", detail.slug)
        assertEquals("tt14849194", detail.imdbId)
        assertEquals(840430L, detail.tmdbId)
        assertEquals(LocalDate.of(2023, 10, 27), detail.releasedDate)
        assertEquals("AhKLpJmHhIg", detail.youtubeTrailerKey)
        assertEquals(133, detail.runtimeMinutes)
        assertEquals("Alexander Payne", detail.director)
        assertEquals("A cranky history teacher remains on campus.", detail.overview)
        assertEquals("en", detail.originalLanguage)
        assertEquals("US", detail.country)
        assertEquals("R", detail.certification)

        server.verify(
            getRequestedFor(urlPathEqualTo("/movies/12345"))
                .withoutHeader(HttpHeaders.AUTHORIZATION)
                .withHeader(HttpHeaders.USER_AGENT, equalTo("vault-test/2.0")),
        )
    }

    @Test
    fun `fetchMovies parses plantowatch, completed with last_watched_at, and dropped`() {
        server.stubFor(
            get(urlPathEqualTo("/sync/all-items/movies"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo("Bearer secret-token"))
                .withQueryParam("client_id", equalTo("test-client-id"))
                .withQueryParam("date_from", equalTo("2026-12-24T00:00:00Z"))
                .withQueryParam("extended", absent())
                .willReturn(
                    okJson(
                        """
                        {
                          "movies": [
                            {
                              "status": "plantowatch",
                              "added_to_watchlist_at": "2026-12-24T12:00:00Z",
                              "movie": {
                                "title": "The Holdovers",
                                "year": 2023,
                                "poster": "p1",
                                "ids": { "simkl": 12345, "slug": "the-holdovers", "imdb": "tt14849194", "tmdb": 840430 }
                              }
                            },
                            {
                              "status": "completed",
                              "last_watched_at": "2026-12-20T21:30:00Z",
                              "movie": {
                                "title": "Ex Machina",
                                "year": 2015,
                                "ids": { "simkl": 67890, "tmdb": 264660 }
                              }
                            }
                          ]
                        }
                        """.trimIndent(),
                    ),
                ),
        )

        val items =
            client.fetchMovies(
                SimklCredentials("secret-token"),
                dateFrom = "2026-12-24T00:00:00Z",
            )
        assertEquals(2, items.size)
        assertEquals(SimklMovieStatus.PLAN_TO_WATCH, items[0].status)
        assertEquals(840430L, items[0].tmdbId)
        assertEquals(SimklMovieStatus.COMPLETED, items[1].status)
        assertEquals(OffsetDateTime.parse("2026-12-20T21:30:00Z"), items[1].watchedAt)
    }

    @Test
    fun `fetchMovies handles explicit null movies array`() {
        server.stubFor(
            get(urlPathEqualTo("/sync/all-items/movies"))
                .willReturn(okJson("""{"movies": null}""")),
        )

        val creds = SimklCredentials("secret-token")
        assertFailsWith<SimklUpstreamException> { client.fetchMovies(creds) }
        assertFailsWith<SimklUpstreamException> { client.trackedMovieIds(creds) }
    }

    @Test
    fun `an explicitly empty membership is authoritative`() {
        server.stubFor(get(urlPathEqualTo("/sync/all-items/movies")).willReturn(okJson("""{"movies":[]}""")))
        val creds = SimklCredentials("token")
        assertTrue(client.trackedMovieIds(creds).isEmpty())
        assertTrue(client.fetchMovies(creds).isEmpty())
    }

    @Test
    fun `fetchActivities maps 401 and 429 with Retry-After`() {
        server.stubFor(
            get(urlPathEqualTo("/sync/activities"))
                .willReturn(unauthorized()),
        )

        assertThrows<SimklUnauthorizedException> {
            client.fetchActivities(SimklCredentials("expired"))
        }

        server.stubFor(
            get(urlPathEqualTo("/sync/activities"))
                .willReturn(aResponse().withStatus(429).withHeader(HttpHeaders.RETRY_AFTER, "30")),
        )

        val rateLimited =
            assertThrows<SimklRateLimitException> {
                client.fetchActivities(SimklCredentials("valid"))
            }
        assertEquals(30L, rateLimited.retryAfterSeconds)
    }

    @Test
    fun `fetchMovieDetail returns null on 404 and maps 429 with Retry-After`() {
        server.stubFor(
            get(urlPathEqualTo("/movies/404"))
                .willReturn(aResponse().withStatus(404)),
        )
        assertNull(catalog.fetchMovieDetail(404L))

        server.stubFor(
            get(urlPathEqualTo("/movies/429"))
                .willReturn(aResponse().withStatus(429).withHeader(HttpHeaders.RETRY_AFTER, "12")),
        )
        val rateLimited =
            assertThrows<SimklRateLimitException> {
                catalog.fetchMovieDetail(429L)
            }
        assertEquals(12L, rateLimited.retryAfterSeconds)
    }

    @Test
    fun `empty account timestamps are valid but absent or invalid fields fail closed`() {
        val creds = SimklCredentials("token")
        val body = emptyActivities
        fun stub(json: String) {
            server.stubFor(get(urlPathEqualTo("/sync/activities")).willReturn(okJson(json)))
        }
        stub(body)
        assertNull(client.fetchActivities(creds).all)
        stub(body.replace("removed_from_list", "unknown"))
        assertFailsWith<SimklUpstreamException> { client.fetchActivities(creds) }
        stub(body.replaceFirst("null", "\"invalid\""))
        assertFailsWith<SimklUpstreamException> { client.fetchActivities(creds) }
    }

    @Test
    fun `oversize delta splits by status preserving the exact cursor and fails on incomplete bucket`() {
        val base = "/sync/all-items/movies"
        server.stubFor(get(urlPathEqualTo("/sync/activities")).willReturn(okJson(emptyActivities)))
        val cursor = "2026-01-01T00:00:00Z"
        val creds = SimklCredentials("token")
        server.stubFor(
            get(urlPathEqualTo(base)).willReturn(okJson("""{"error":"max_items","code":400}""").withStatus(400)),
        )
        SimklMovieStatus.entries.forEachIndexed { index, status ->
            val json = """{"movies":[{"status":"${status.code}","movie":{"title":"A","ids":{"simkl":${index + 1}}}}]}"""
            server.stubFor(
                get(
                    urlPathEqualTo("$base/${status.code}"),
                ).withQueryParam("date_from", equalTo(cursor)).willReturn(okJson(json)),
            )
        }
        assertEquals(SimklMovieStatus.entries, client.fetchMovies(creds, cursor).map { it.status })
        server.stubFor(
            get(urlPathEqualTo("$base/dropped"))
                .willReturn(okJson("""{"error":"max_items"}""").withStatus(400)),
        )
        val excess = assertFailsWith<SimklUpstreamException> { client.fetchMovies(creds, cursor) }
        assertTrue(excess.message.orEmpty().contains("per-status limit for dropped"))
        server.stubFor(get(urlPathEqualTo("$base/dropped")).willReturn(okJson("{}")))
        assertFailsWith<SimklUpstreamException> { client.fetchMovies(creds, cursor) }
    }

    @Test
    fun `duplicate membership is never authoritative`() {
        val item = """{"movie":{"ids":{"simkl":1}}}"""
        server.stubFor(get(urlPathEqualTo("/sync/all-items/movies")).willReturn(okJson("""{"movies":[$item,$item]}""")))
        assertFailsWith<SimklUpstreamException> { client.trackedMovieIds(SimklCredentials("token")) }
    }

    @Test
    fun `split membership rejects a list that changed between requests`() {
        val base = "/sync/all-items/movies"
        val activity = "/sync/activities"
        server.stubFor(get(urlPathEqualTo(base)).willReturn(okJson("""{"error":"max_items"}""").withStatus(400)))
        for (status in SimklMovieStatus.entries) {
            server.stubFor(
                get(urlPathEqualTo(base + "/" + status.code))
                    .withQueryParam("extended", equalTo("simkl_ids_only"))
                    .willReturn(okJson("""{"movies":[]}""")),
            )
        }
        server.stubFor(
            get(urlPathEqualTo(activity))
                .inScenario("move")
                .whenScenarioStateIs("Started")
                .willReturn(okJson(emptyActivities))
                .willSetStateTo("changed"),
        )
        val updated = emptyActivities.replace("\"all\":null", "\"all\":\"2026-01-01T10:00:00Z\"")
        server.stubFor(
            get(urlPathEqualTo(activity))
                .inScenario("move")
                .whenScenarioStateIs("changed")
                .willReturn(okJson(updated)),
        )
        val failure = assertFailsWith<SimklUpstreamException> { client.trackedMovieIds(SimklCredentials("token")) }
        assertTrue(failure.message.orEmpty().contains("changed during split"))
    }

    @Test
    fun `short and daily limits use different fallback delays`() {
        fun retry(code: String): Long {
            server.stubFor(
                get(urlPathEqualTo("/sync/activities"))
                    .willReturn(okJson("""{"error":"$code","code":429}""").withStatus(429)),
            )
            return requireNotNull(
                assertFailsWith<SimklRateLimitException> {
                    client.fetchActivities(SimklCredentials("token"))
                }.retryAfterSeconds,
            )
        }
        assertEquals(1L, retry("rate_limit"))
        assertEquals(90_000L, retry("user_limit_exceeded"))
    }

    @Test
    fun `bad artwork is ignored and contradictory statuses are rejected`() {
        val movie = """{"title":"A","ids":{"simkl":7},"poster":"../unsafe"}"""
        val planned = """{"status":"plantowatch","movie":$movie}"""
        val complete = """{"status":"completed","movie":$movie}"""
        val creds = SimklCredentials("token")
        fun stub(items: String) {
            server.stubFor(get(urlPathEqualTo("/sync/all-items/movies")).willReturn(okJson("""{"movies":[$items]}""")))
        }
        stub(planned)
        assertNull(client.fetchMovies(creds).single().posterPath)
        stub("$planned,$complete")
        assertFailsWith<SimklUpstreamException> { client.fetchMovies(creds) }
    }
}
