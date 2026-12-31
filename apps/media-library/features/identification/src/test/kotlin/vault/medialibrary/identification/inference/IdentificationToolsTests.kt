package vault.medialibrary.identification.inference

import io.temporal.client.ActivityCanceledException
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.ai.chat.model.ToolContext
import org.springframework.ai.tool.execution.ToolExecutionException
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.HttpClientErrorException
import org.springframework.web.client.RestClient
import tools.jackson.databind.json.JsonMapper
import vault.medialibrary.identification.Identification
import vault.medialibrary.identification.UnresolvedReason
import vault.medialibrary.identification.VideoResolution
import vault.medialibrary.tmdb.TmdbClient
import vault.medialibrary.tmdb.TmdbProperties
import java.net.URI
import kotlin.test.assertFailsWith

internal class IdentificationToolsTests {
    private val mapper = JsonMapper.builder().build()
    private val builder = RestClient.builder()
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val tmdb =
        TmdbClient(
            builder,
            TmdbProperties(URI("https://tmdb.invalid/3/"), "test-only"),
        )
    private val evidence = IdentificationTools(mapper, tmdb, { mapper.readTree("{}") }, {})
    private val tools = evidence.callbacks().associateBy { it.toolDefinition.name() }

    @Test
    fun `invalid arguments and invented IDs cannot trigger provider requests or acceptance`() {
        assertFailsWith<ToolExecutionException> { call("tmdb_search_movie", """{"query":42}""") }
        assertFailsWith<ToolExecutionException> {
            call("tmdb_search_movie", """{"query":"Title","url":"https://untrusted.invalid"}""")
        }
        assertFailsWith<ToolExecutionException> { call("tmdb_movie_details", """{"tmdbId":999}""") }
        assertFailsWith<ToolExecutionException> {
            call("identify_media", """{"tmdbId":999,"evidenceSummary":"invented"}""")
        }
        assertThat(evidence.decision).isNull()
        server.verify()
    }

    @Test
    fun `only searched and inspected movie produces a terminal decision after yearless search`() {
        server
            .expect(requestTo("https://tmdb.invalid/3/search/movie?api_key=test-only&query=Title"))
            .andRespond(withSuccess("""{"results":[{"id":17,"title":"Title"}]}""", MediaType.APPLICATION_JSON))
        server
            .expect(
                requestTo(
                    "https://tmdb.invalid/3/movie/17?api_key=test-only&append_to_response=release_dates%2Calternative_titles%2Ccredits",
                ),
            ).andRespond(withSuccess("""{"id":17,"title":"Title","runtime":102}""", MediaType.APPLICATION_JSON))
        call("tmdb_search_movie", """{"query":"Title"}""")
        assertFailsWith<ToolExecutionException> {
            call("identify_media", """{"tmdbId":17,"evidenceSummary":"title"}""")
        }
        call("tmdb_movie_details", """{"tmdbId":17}""")
        val acknowledgment =
            call(
                "identify_media",
                """{"tmdbId":17,"evidenceSummary":"Original title and director agree","videoResolution":"1080p"}""",
            )
        assertThat(mapper.readTree(acknowledgment)).isEqualTo(mapper.readTree("""{"decisionRecorded":true}"""))
        assertThat(
            evidence.decision,
        ).isEqualTo(Identification.Identified(17, "Original title and director agree", VideoResolution.FULL_HD))
        server.verify()
    }

    @Test
    fun `unresolved is a valid terminal decision without any provider requests`() {
        val acknowledgment =
            call("report_unresolved", """{"category":"MULTIPLE_MOVIES","reason":"Entry contains multiple works"}""")
        assertThat(mapper.readTree(acknowledgment)).isEqualTo(mapper.readTree("""{"decisionRecorded":true}"""))
        assertThat(
            evidence.decision,
        ).isEqualTo(Identification.Unresolved(UnresolvedReason.MULTIPLE_MOVIES, "Entry contains multiple works"))
        server.verify()
    }

    @Test
    fun `annotated tools generate typed strict schemas and terminal metadata`() {
        val identify = tools.getValue("identify_media")
        val schema = mapper.readTree(identify.toolDefinition.inputSchema())
        assertThat(
            schema
                .path("properties")
                .propertyNames()
                .toList(),
        ).containsExactlyInAnyOrder("tmdbId", "evidenceSummary", "videoResolution")
        assertThat(identify.toolMetadata.returnDirect()).isTrue()
        assertThat(
            tools
                .getValue("report_unresolved")
                .toolMetadata
                .returnDirect(),
        ).isTrue()
        assertThat(
            tools
                .getValue("source_details")
                .toolMetadata
                .returnDirect(),
        ).isFalse()
        assertFailsWith<ToolExecutionException> {
            identify.call("""{"tmdbId":"17","evidenceSummary":"invalid coercion"}""")
        }
        assertFailsWith<ToolExecutionException> {
            tools
                .getValue(
                    "report_unresolved",
                ).call("""{"category":"AMBIGUOUS","reason":"x","unexpected":true}""", ToolContext(emptyMap()))
        }
        server.verify()
    }

    @Test
    fun `source failures and cancellation escape annotated callbacks without becoming model feedback`() {
        val failures =
            listOf(
                HttpClientErrorException(HttpStatus.TOO_MANY_REQUESTS, "PRIVATE_PROVIDER_BODY"),
                ActivityCanceledException(),
            )
        for (failure in failures) {
            val tool =
                IdentificationTools(mapper, tmdb, { throw failure }, {})
                    .callbacks()
                    .single { it.toolDefinition.name() == "source_details" }
            val thrown = runCatching { tool.call("{}", ToolContext(emptyMap())) }.exceptionOrNull()
            assertThat(thrown).isSameAs(failure)
        }
        server.verify()
    }

    @Test
    fun `dynamic search rate limits escape native function callbacks unchanged`() {
        server
            .expect(requestTo("https://tmdb.invalid/3/search/movie?api_key=test-only&query=Title"))
            .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS))
        assertFailsWith<HttpClientErrorException.TooManyRequests> {
            call("tmdb_search_movie", """{"query":"Title"}""")
        }
        server.verify()
    }

    @Test
    fun `search and movie detail responses are projected to compact identification fields`() {
        val searchResults =
            (1..15).joinToString(",") { i ->
                """{"id":$i,"title":"Film $i","poster_path":"/p$i.jpg","backdrop_path":"/b$i.jpg","genre_ids":[18],"vote_count":500,"overview":"${"x".repeat(
                    240,
                )}"}"""
            }
        server
            .expect(requestTo("https://tmdb.invalid/3/search/movie?api_key=test-only&query=Film"))
            .andRespond(
                withSuccess(
                    """{"page":1,"total_pages":2,"total_results":15,"results":[$searchResults]}""",
                    MediaType.APPLICATION_JSON,
                ),
            )
        val cast = (1..20).joinToString(
            ",",
        ) { i -> """{"name":"Actor $i","profile_path":"/a$i.jpg","credit_id":"c$i"}""" }
        val crew =
            """{"name":"Jane Director","job":"Director","profile_path":"/d.jpg"},""" +
                (1..50).joinToString(
                    ",",
                ) { i -> """{"name":"Grip $i","job":"Best Boy Grip","profile_path":"/g$i.jpg"}""" }
        val detailJson =
            """
            {
              "id": 1,
              "imdb_id": "tt0000001",
              "title": "Film 1",
              "original_title": "Original Film 1",
              "release_date": "2024-05-01",
              "runtime": 115,
              "poster_path": "/poster.jpg",
              "backdrop_path": "/backdrop.jpg",
              "budget": 10000000,
              "genres": [{"id": 18, "name": "Drama"}],
              "credits": {"cast": [$cast], "crew": [$crew]},
              "alternative_titles": {"titles": [{"iso_3166_1":"FR","title":"Le Film 1"},{"iso_3166_1":"US","title":"Film 1"}]},
              "release_dates": {"results": [
                {"iso_3166_1":"FR","release_dates":[{"release_date":"2023-05-20T00:00:00.000Z","type":1}]},
                {"iso_3166_1":"US","release_dates":[{"release_date":"2024-05-01T00:00:00.000Z","type":3}]}
              ]}
            }
            """.trimIndent()
        server
            .expect(
                requestTo(
                    "https://tmdb.invalid/3/movie/1?api_key=test-only&append_to_response=release_dates%2Calternative_titles%2Ccredits",
                ),
            ).andRespond(withSuccess(detailJson, MediaType.APPLICATION_JSON))

        val projectedSearch = mapper.readTree(call("tmdb_search_movie", """{"query":"Film"}"""))
        assertThat(projectedSearch.path("results").size()).isEqualTo(15)
        assertThat(projectedSearch.path("results")[0].has("poster_path")).isFalse()
        assertThat(
            projectedSearch
                .path("results")[0]
                .path("overview")
                .asString()
                .length,
        ).isLessThanOrEqualTo(180)

        val projectedDetail = mapper.readTree(call("tmdb_movie_details", """{"tmdbId":1}"""))
        assertThat(projectedDetail.path("directors").toList().map { it.asString() }).containsExactly("Jane Director")
        assertThat(projectedDetail.path("top_cast").size()).isEqualTo(6)
        assertThat(projectedDetail.path("alternative_titles").toList().map { it.asString() })
            .containsExactly("Le Film 1")
        assertThat(projectedDetail.path("release_years").toList().map { it.asInt() }).containsExactly(2023, 2024)
        assertThat(projectedDetail.has("credits")).isFalse()
        assertThat(projectedDetail.has("poster_path")).isFalse()
        assertThat(projectedDetail.toString().length).isLessThan(detailJson.length / 5)
        server.verify()
    }

    @Test
    fun `TV and person IDs cannot qualify as movie candidates even after a yearless search`() {
        server
            .expect(requestTo("https://tmdb.invalid/3/search/tv?api_key=test-only&query=Fargo"))
            .andRespond(withSuccess("""{"results":[{"id":7,"name":"Fargo"}]}""", MediaType.APPLICATION_JSON))
        server
            .expect(requestTo("https://tmdb.invalid/3/search/multi?api_key=test-only&query=Fargo"))
            .andRespond(
                withSuccess(
                    """{"results":[{"id":7,"media_type":"person","name":"Fargo"}]}""",
                    MediaType.APPLICATION_JSON,
                ),
            )
        call("tmdb_search_tv", """{"query":"Fargo"}""")
        call("tmdb_search_multi", """{"query":"Fargo"}""")
        assertFailsWith<ToolExecutionException> { call("tmdb_movie_details", """{"tmdbId":7}""") }
        server.verify()
    }

    @Test
    fun `an unrelated yearless search cannot qualify another candidate`() {
        fun respond(path: String, body: String) {
            server
                .expect(
                    requestTo("https://tmdb.invalid/3/$path"),
                ).andRespond(withSuccess(body, MediaType.APPLICATION_JSON))
        }
        respond("search/movie?api_key=test-only&query=Film&year=2024", """{"results":[{"id":17,"title":"Film"}]}""")
        respond("search/movie?api_key=test-only&query=Other", """{"results":[{"id":99,"title":"Other"}]}""")
        respond(
            "movie/17?api_key=test-only&append_to_response=release_dates%2Calternative_titles%2Ccredits",
            """{"id":17,"title":"Film"}""",
        )
        call("tmdb_search_movie", """{"query":"Film","year":"2024"}""")
        call("tmdb_search_movie", """{"query":"Other"}""")
        repeat(2) { call("tmdb_movie_details", """{"tmdbId":17}""") }
        assertFailsWith<ToolExecutionException> {
            call("identify_media", """{"tmdbId":17,"evidenceSummary":"title"}""")
        }
        assertThat(evidence.decision).isNull()
        server.verify()
    }

    @Test
    fun `reported resolution aliases normalize and unknowns remain absent`() {
        assertThat(VideoResolution.reported(" 4K ")).isEqualTo(VideoResolution.UHD)
        assertThat(VideoResolution.reported("Full HD")).isEqualTo(VideoResolution.FULL_HD)
        assertThat(VideoResolution.reported("720P")).isEqualTo(VideoResolution.HD)
        assertThat(VideoResolution.reported("720p or 1080p")).isNull()
        assertThat(VideoResolution.reported(null)).isNull()
    }

    private fun call(name: String, json: String): String = tools.getValue(name).call(json)
}
