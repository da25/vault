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
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.http.HttpHeaders
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.web.client.RestClient
import org.springframework.web.client.support.RestClientAdapter
import org.springframework.web.service.invoker.HttpServiceProxyFactory
import java.net.http.HttpClient
import java.time.LocalDate
import java.time.OffsetDateTime
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SimklClientTests {
    private lateinit var server: WireMockServer
    private lateinit var client: SimklClient

    @BeforeEach
    fun setUp() {
        server = WireMockServer(wireMockConfig().dynamicPort())
        server.start()

        val settings =
            SimklSettings(
                clientId = "test-client-id",
                appName = "vault-test",
                appVersion = "2.0",
            )
        val interceptor = SimklRequestInterceptor(settings)
        val pacing = SimklRequestPacing(settings)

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
        val noRedirectFactory =
            JdkClientHttpRequestFactory(
                HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build(),
            )
        val publicFactory =
            HttpServiceProxyFactory
                .builderFor(
                    RestClientAdapter.create(
                        RestClient
                            .builder()
                            .requestFactory(noRedirectFactory)
                            .baseUrl(server.baseUrl())
                            .requestInterceptor(interceptor)
                            .build(),
                    ),
                ).build()

        client =
            SimklClient(
                usersApi = authedFactory.createClient(SimklUsersApi::class.java),
                syncApi = authedFactory.createClient(SimklSyncApi::class.java),
                catalogApi = publicFactory.createClient(SimklCatalogApi::class.java),
            )
    }

    @AfterEach
    fun tearDown() {
        server.stop()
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

        val detail = client.fetchMovieDetail(12345L)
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
    fun `resolveSimklIdByTmdb reads 301 Location header without following redirect and returns null on 404`() {
        server.stubFor(
            get(urlPathEqualTo("/redirect"))
                .withQueryParam("to", equalTo("simkl"))
                .withQueryParam("type", equalTo("movie"))
                .withQueryParam("tmdb", equalTo("27205"))
                .withQueryParam("client_id", equalTo("test-client-id"))
                .willReturn(
                    aResponse()
                        .withStatus(301)
                        .withHeader(HttpHeaders.LOCATION, "https://simkl.com/movies/472214/inception"),
                ),
        )
        server.stubFor(
            get(urlPathEqualTo("/redirect"))
                .withQueryParam("tmdb", equalTo("999999"))
                .willReturn(aResponse().withStatus(404)),
        )

        assertEquals(472214L, client.resolveSimklIdByTmdb(27205L))
        assertNull(client.resolveSimklIdByTmdb(999999L))
        server.verify(
            getRequestedFor(urlPathEqualTo("/redirect"))
                .withQueryParam("tmdb", equalTo("27205"))
                .withoutHeader(HttpHeaders.AUTHORIZATION),
        )
    }

    @Test
    fun `fetchAllMovies parses plantowatch, completed with last_watched_at, and dropped`() {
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
            client.fetchAllMovies(
                SimklCredentials("secret-token", "9343479"),
                dateFrom = "2026-12-24T00:00:00Z",
            )
        assertEquals(2, items.size)
        assertEquals(SimklMovieStatus.PLAN_TO_WATCH, items[0].status)
        assertEquals(840430L, items[0].tmdbId)
        assertEquals(SimklMovieStatus.WATCHED, items[1].status)
        assertEquals(OffsetDateTime.parse("2026-12-20T21:30:00Z"), items[1].watchedAt)
    }

    @Test
    fun `fetchAllMovies handles explicit null movies array`() {
        server.stubFor(
            get(urlPathEqualTo("/sync/all-items/movies"))
                .willReturn(okJson("""{"movies": null}""")),
        )

        val items = client.fetchAllMovies(SimklCredentials("secret-token", "9343479"))
        assertTrue(items.isEmpty())
    }

    @Test
    fun `fetchActivities maps 401 and 429 with Retry-After`() {
        server.stubFor(
            get(urlPathEqualTo("/sync/activities"))
                .willReturn(unauthorized()),
        )

        assertThrows<SimklUnauthorizedException> {
            client.fetchActivities(SimklCredentials("expired", "9343479"))
        }

        server.stubFor(
            get(urlPathEqualTo("/sync/activities"))
                .willReturn(aResponse().withStatus(429).withHeader(HttpHeaders.RETRY_AFTER, "30")),
        )

        val rateLimited =
            assertThrows<SimklRateLimitException> {
                client.fetchActivities(SimklCredentials("valid", "9343479"))
            }
        assertEquals(30L, rateLimited.retryAfterSeconds)
    }

    @Test
    fun `fetchMovieDetail returns null on 404 and maps 429 with Retry-After`() {
        server.stubFor(
            get(urlPathEqualTo("/movies/404"))
                .willReturn(aResponse().withStatus(404)),
        )
        assertNull(client.fetchMovieDetail(404L))

        server.stubFor(
            get(urlPathEqualTo("/movies/429"))
                .willReturn(aResponse().withStatus(429).withHeader(HttpHeaders.RETRY_AFTER, "12")),
        )
        val rateLimited =
            assertThrows<SimklRateLimitException> {
                client.fetchMovieDetail(429L)
            }
        assertEquals(12L, rateLimited.retryAfterSeconds)
    }
}
