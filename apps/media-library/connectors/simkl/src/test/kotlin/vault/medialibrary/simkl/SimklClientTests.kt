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
import org.springframework.web.client.RestClient
import org.springframework.web.client.support.RestClientAdapter
import org.springframework.web.service.invoker.HttpServiceProxyFactory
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
    fun `fetchMovieDetail omits Authorization and sends Simkl citizenship metadata`() {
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
                          "runtime": 133,
                          "ratings": { "imdb": { "rating": 7.9 } },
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
        assertEquals("AhKLpJmHhIg", detail.youtubeTrailerKey)
        assertEquals(7.9, detail.rating)
        assertEquals(133, detail.runtimeMinutes)
        assertEquals("Alexander Payne", detail.director)

        server.verify(
            getRequestedFor(urlPathEqualTo("/movies/12345"))
                .withoutHeader(HttpHeaders.AUTHORIZATION)
                .withHeader(HttpHeaders.USER_AGENT, equalTo("vault-test/2.0")),
        )
    }

    @Test
    fun `fetchPlanToWatchMovies forwards Bearer token and optional date_from`() {
        server.stubFor(
            get(urlPathEqualTo("/sync/all-items/movies/plantowatch"))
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
                              "added_to_watchlist_at": "2026-12-24T12:00:00Z",
                              "movie": {
                                "title": "The Holdovers",
                                "year": 2023,
                                "poster": "p1",
                                "ids": { "simkl": 12345, "slug": "the-holdovers", "imdb": "tt14849194", "tmdb": 840430 }
                              }
                            }
                          ]
                        }
                        """.trimIndent(),
                    ),
                ),
        )

        val items =
            client.fetchPlanToWatchMovies(
                SimklCredentials("secret-token", "9343479"),
                dateFrom = "2026-12-24T00:00:00Z",
            )
        assertEquals(1, items.size)
        assertEquals(12345L, items.first().simklId)
        assertEquals("The Holdovers", items.first().title)
        assertEquals(840430L, items.first().tmdbId)
    }

    @Test
    fun `fetchPlanToWatchMovies handles explicit null movies array`() {
        server.stubFor(
            get(urlPathEqualTo("/sync/all-items/movies/plantowatch"))
                .willReturn(okJson("""{"movies": null}""")),
        )

        val items = client.fetchPlanToWatchMovies(SimklCredentials("secret-token", "9343479"))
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
