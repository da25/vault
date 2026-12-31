package vault.medialibrary.tmdb

import com.github.tomakehurst.wiremock.client.WireMock.equalTo
import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.notFound
import com.github.tomakehurst.wiremock.client.WireMock.okJson
import com.github.tomakehurst.wiremock.client.WireMock.serverError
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

    private fun client() =
        TmdbClient(RestClient.builder(), TmdbProperties(URI(server.baseUrl() + "/3/"), "synthetic-key"))

    @Test
    fun `reserved characters and original Unicode reach provider verbatim and unknown response fields survive`() {
        val query = "狂野时代 + {title}&? / original"
        server.stubFor(
            get(urlPathEqualTo("/3/search/movie"))
                .withQueryParam("query", equalTo(query))
                .withQueryParam("api_key", equalTo("synthetic-key"))
                .willReturn(okJson("""{"results":[{"id":7,"unknown":"retained"}],"extra":42}""")),
        )
        val response = client().searchMovies(query)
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
            assertThatThrownBy { client().searchMovies("Film") }.isInstanceOf(TmdbInvalidResponseException::class.java)
        }
    }

    @Test
    fun `reject invalid identity and title while allowing missing release date`() {
        for (body in listOf(
            """{"id":"7","title":"Title"}""",
            """{"id":7,"title":42}""",
        )) {
            server.stubFor(get(urlPathEqualTo("/3/movie/7")).willReturn(okJson(body)))
            assertThatThrownBy { client().movie(7) }.isInstanceOf(TmdbInvalidResponseException::class.java)
        }
        server.stubFor(
            get(urlPathEqualTo("/3/movie/7"))
                .willReturn(okJson("""{"id":7,"title":"Title","release_date":""}""")),
        )
        assertThat(client().movie(7).releasedDate).isNull()
    }

    @Test
    fun `movie selects English backdrop and official trailer`() {
        val tmdbPayload =
            """
            {
              "id": 42,
              "title": "Dune: Part Two",
              "release_date": "2024-02-28",
              "backdrop_path": "/default.jpg",
              "poster_path": "/title.jpg",
              "genres": [{"id": 12, "name": "Adventure"}],
              "runtime": 166,
              "images": {
                "backdrops": [
                  {"iso_639_1": null, "file_path": "/textless.jpg", "vote_count": 99, "vote_average": 9.0},
                  {"iso_639_1": "en", "file_path": "/en-low.jpg", "vote_count": 2, "vote_average": 7.0},
                  {"iso_639_1": "en", "file_path": "/en-top.jpg", "vote_count": 12, "vote_average": 8.4}
                ]
              },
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
                .withQueryParam("append_to_response", equalTo("videos,images"))
                .withQueryParam("include_image_language", equalTo("en,null"))
                .willReturn(okJson(tmdbPayload)),
        )

        val movie = client().movie(42)
        assertThat(movie.backdropUrl).isEqualTo("https://image.tmdb.org/t/p/w1280/en-top.jpg")
        assertThat(movie.imdbId).isNull()
        assertThat(movie.releasedDate.toString()).isEqualTo("2024-02-28")
        assertThat(movie.genres).containsExactly("Adventure")
        assertThat(movie.runtimeMinutes).isEqualTo(166)
        assertThat(movie.posterUrl).isEqualTo("https://image.tmdb.org/t/p/w500/title.jpg")
        assertThat(movie.youtubeTrailerKey).isEqualTo("official-en")
    }

    @Test
    fun `malformed optional resources do not invalidate a movie`() {
        server.stubFor(
            get(urlPathEqualTo("/3/movie/7")).willReturn(
                okJson(
                    """{"id":7,"title":"Film","videos":{"results":[42,{"site":1}]},"images":[],"genres":[false],"release_date":"bad","poster_path":"//invalid"}""",
                ),
            ),
        )
        val movie = client().movie(7)
        assertThat(movie.title).isEqualTo("Film")
        assertThat(movie.youtubeTrailerKey).isNull()
        assertThat(movie.posterUrl).isNull()
        assertThat(movie.releasedDate).isNull()
    }

    @Test
    fun `evidence requires a matching numeric identity`() {
        for (id in listOf("8", "\"7\"")) {
            server.stubFor(get(urlPathEqualTo("/3/movie/7")).willReturn(okJson("""{"id":$id,"title":"Film"}""")))
            assertThatThrownBy { client().movieEvidence(7) }.isInstanceOf(TmdbInvalidResponseException::class.java)
        }
    }

    @Test
    fun `neutral backdrop precedes default and invalid paths are ignored`() {
        val images = TmdbImages(URI("https://images.invalid/"), "w1280")
        val mapper = JsonMapper.builder().build()
        val movie = mapper.readTree(
            """{"backdrop_path":"/default.jpg","images":{"backdrops":[{"iso_639_1":null,"file_path":"/neutral.jpg"}]}}""",
        )
        assertThat(images.backdrop(movie)).endsWith("/neutral.jpg")
        assertThat(images.backdrop(mapper.readTree("""{"backdrop_path":"/default.jpg"}"""))).endsWith("/default.jpg")
        assertThat(images.backdrop(mapper.readTree("""{"backdrop_path":"/../unsafe.jpg"}"""))).isNull()
    }
}
