package vault.medialibrary.identification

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
import vault.medialibrary.provider.tmdb.FanartClient
import vault.medialibrary.provider.tmdb.FanartSettings
import vault.medialibrary.provider.tmdb.TmdbClient
import vault.medialibrary.provider.tmdb.TmdbSettings
import java.net.URI
import kotlin.test.assertFailsWith

internal class IdentificationToolsTests {
    private val mapper = JsonMapper.builder().build()
    private val builder = RestClient.builder()
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val tmdb =
        TmdbClient(
            builder,
            TmdbSettings(URI("https://tmdb.invalid/3/"), "test-only"),
            FanartClient(builder, FanartSettings(URI("https://fanart.invalid/v3/"), "test-only")),
        )
    private val evidence = IdentificationTools(mapper, tmdb, { mapper.readTree("{}") }, {})
    private val tools = evidence.callbacks().associateBy { it.toolDefinition.name() }

    @Test
    fun `invalid arguments and invented IDs cannot trigger provider requests or acceptance`() {
        assertFailsWith<ToolExecutionException> { call("tmdb_search_movie", """{"query":42}""") }
        assertFailsWith<ToolExecutionException> {
            call("tmdb_search_movie", """{"query":"Title","url":"https://untrusted.invalid"}""")
        }
        assertFailsWith<ToolExecutionException> { call("tmdb_movie_details", """{"movie_id":999}""") }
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
        call("tmdb_movie_details", """{"movie_id":17}""")
        val acknowledgment =
            call(
                "identify_media",
                """{"tmdbId":17,"evidenceSummary":"Original title and director agree","videoResolution":"1080p"}""",
            )
        assertThat(mapper.readTree(acknowledgment)).isEqualTo(mapper.readTree("""{"decisionRecorded":true}"""))
        assertThat(
            evidence.decision,
        ).isEqualTo(Identification.Identified(17, "Original title and director agree", "1080p"))
        server.verify()
    }

    @Test
    fun `unresolved is a valid terminal decision without any provider requests`() {
        val acknowledgment = call("report_unresolved", """{"reason":"Entry contains multiple works"}""")
        assertThat(mapper.readTree(acknowledgment)).isEqualTo(mapper.readTree("""{"decisionRecorded":true}"""))
        assertThat(evidence.decision).isEqualTo(Identification.Unresolved("Entry contains multiple works"))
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
            tools.getValue("report_unresolved").call("""{"reason":"x","unexpected":true}""", ToolContext(emptyMap()))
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

    private fun call(name: String, json: String): String = tools.getValue(name).call(json)
}
