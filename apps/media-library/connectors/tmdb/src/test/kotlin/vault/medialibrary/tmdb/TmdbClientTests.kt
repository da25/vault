package vault.medialibrary.tmdb

import com.github.tomakehurst.wiremock.client.WireMock.equalTo
import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.okJson
import com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo
import com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig
import com.github.tomakehurst.wiremock.junit5.WireMockExtension
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import org.springframework.web.client.RestClient
import tools.jackson.databind.json.JsonMapper
import java.net.URI

internal class TmdbClientTests {
    @JvmField
    @RegisterExtension
    val server: WireMockExtension =
        WireMockExtension
            .newInstance()
            .options(wireMockConfig().bindAddress("127.0.0.1").dynamicPort())
            .build()

    private fun client(): TmdbClient =
        TmdbClient(RestClient.builder(), TmdbSettings(URI(server.baseUrl() + "/3/"), "synthetic-key"))

    @Test
    fun `reserved characters and original Unicode reach provider verbatim and unknown response fields survive`() {
        val query = "狂野时代 + {title}&? / original"
        server.stubFor(
            get(urlPathEqualTo("/3/search/movie"))
                .withQueryParam("query", equalTo(query))
                .withQueryParam("api_key", equalTo("synthetic-key"))
                .willReturn(okJson("""{"results":[{"id":7,"unknown":"retained"}],"extra":42}""")),
        )
        val response =
            client().get(
                "search/movie",
                mapOf(
                    "query" to
                        JsonMapper
                            .builder()
                            .build()
                            .valueToTree(query),
                ),
            )
        assertThat(response.path("extra").asInt()).isEqualTo(42)
        assertThat(
            response
                .path("results")
                .path(0)
                .path("unknown")
                .asString(),
        ).isEqualTo("retained")
        server.verify(1, getRequestedFor(urlPathEqualTo("/3/search/movie")))
    }

    @Test
    fun `malformed provider results never become empty successful search evidence`() {
        for (body in listOf("[]", "{}", """{"results":{}}""", """{"results":[{"id":"7"}]}""")) {
            server.stubFor(get(urlPathEqualTo("/3/search/movie")).willReturn(okJson(body)))
            assertThatThrownBy { client().get("search/movie") }.isInstanceOf(TmdbInvalidResponse::class.java)
        }
    }

    @Test
    fun `canonical details reject coerced title ID and date and accept unknown release date`() {
        for (body in listOf(
            """{"id":"7","title":"Title"}""",
            """{"id":7,"title":42}""",
            """{"id":7,"title":"Title","release_date":"bad"}""",
        )) {
            server.stubFor(get(urlPathEqualTo("/3/movie/7")).willReturn(okJson(body)))
            assertThatThrownBy { client().canonicalMovie(7) }.isInstanceOf(TmdbInvalidResponse::class.java)
        }
        server.stubFor(
            get(urlPathEqualTo("/3/movie/7"))
                .willReturn(okJson("""{"id":7,"title":"Title","release_date":""}""")),
        )
        assertThat(client().canonicalMovie(7).year).isNull()
    }

    @Test
    fun `canonical details select textless TMDB backdrop and official English trailer`() {
        val tmdbPayload =
            """
            {
              "id": 42,
              "title": "Dune: Part Two",
              "release_date": "2024-02-28",
              "backdrop_path": "/default.jpg",
              "videos": {
                "results": [
                  {"site": "YouTube", "type": "Trailer", "official": false, "iso_639_1": "en", "key": "unofficial"},
                  {"site": "YouTube", "type": "Trailer", "official": true, "iso_639_1": "fr", "key": "official-fr"},
                  {"site": "YouTube", "type": "Trailer", "official": true, "iso_639_1": "en", "key": "official-en"}
                ]
              }
            }
            """.trimIndent()
        server.stubFor(
            get(urlPathEqualTo("/3/movie/42"))
                .withQueryParam("append_to_response", equalTo("videos"))
                .willReturn(okJson(tmdbPayload)),
        )

        val canonical = client().canonicalMovie(42)
        assertThat(canonical.backdropUrl).isEqualTo("https://image.tmdb.org/t/p/w1280/default.jpg")
        assertThat(canonical.youtubeTrailerKey).isEqualTo("official-en")
    }
}
