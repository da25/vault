package vault.medialibrary.identification

import io.micrometer.observation.ObservationRegistry
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.ai.chat.client.ChatClient
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor
import org.springframework.ai.chat.messages.AssistantMessage
import org.springframework.ai.chat.model.ChatModel
import org.springframework.ai.chat.model.ChatResponse
import org.springframework.ai.chat.model.Generation
import org.springframework.ai.chat.prompt.Prompt
import org.springframework.ai.model.tool.ToolCallingChatOptions
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient
import tools.jackson.databind.json.JsonMapper
import vault.medialibrary.MovieMetadata
import vault.medialibrary.connection.SourceDetailsReader
import vault.medialibrary.inventory.ScanPolicy
import vault.medialibrary.inventory.ScanRequest
import vault.medialibrary.inventory.ScanScope
import vault.medialibrary.tmdb.FanartClient
import vault.medialibrary.tmdb.FanartSettings
import vault.medialibrary.tmdb.TmdbClient
import vault.medialibrary.tmdb.TmdbSettings
import java.net.URI
import java.time.Duration
import java.time.Instant
import java.util.UUID

internal class EntryIdentifierTests {
    @Test
    fun `complete tool attempt fetches canonical metadata again before the only database acceptance`() {
        val builder = RestClient.builder()
        val server = MockRestServiceServer.bindTo(builder).build()

        fun response(path: String, body: String) {
            server
                .expect(requestTo("https://tmdb.invalid/3/$path"))
                .andRespond(withSuccess(body, MediaType.APPLICATION_JSON))
        }
        response("search/movie?api_key=test&query=Original", """{"results":[{"id":17,"title":"Original"}]}""")
        response(
            "movie/17?api_key=test&append_to_response=release_dates%2Calternative_titles%2Ccredits",
            """{"id":17,"title":"Original","runtime":102}""",
        )
        response(
            "movie/17?api_key=test&append_to_response=videos%2Cimages&include_image_language=en%2Cnull",
            """{"id":17,"title":"Canonical","release_date":"2025-01-01","imdb_id":"tt-test"}""",
        )
        server
            .expect(requestTo("https://fanart.invalid/v3/movies/17?api_key=test"))
            .andRespond(withSuccess("""{"moviethumb":[]}""", MediaType.APPLICATION_JSON))
        val model =
            ScriptedModel(
                listOf(
                    "tmdb_search_movie" to """{"query":"Original"}""",
                    "tmdb_movie_details" to """{"movie_id":17}""",
                    "identify_media" to """{"tmdbId":17,"evidenceSummary":"Title agrees"}""",
                ),
            )
        val policy =
            IdentificationPolicy(
                "test",
                IDENTIFICATION_PROMPT_VERSION,
                100,
                4,
                16,
                Duration.ofMinutes(10),
                Duration.ofMinutes(30),
                Duration.ofMinutes(2),
                3,
            )
        val scan =
            ScanPolicy(
                100,
                Duration.ofMinutes(10),
                Duration.ofMinutes(30),
                Duration.ofSeconds(60),
                3,
                Duration.ofMinutes(2),
            )
        val scope = ScanScope(ScanRequest(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), scan), 1)
        val command = IdentificationCommand(scope, UUID.randomUUID(), policy)
        val deadline = Instant.now().plusSeconds(60)
        val snapshot = EntrySnapshot(command, "source", "原始 Original (2025)", "hash", 12, UUID.randomUUID(), deadline)
        val repository = mockk<IdentificationRepository>()
        every { repository.begin(command, 1, deadline) } returns snapshot
        every { repository.findAcceptedByHash("hash", policy.identificationVersion) } returns null
        val identified = Identification.Identified(17, "Title agrees", null)
        val metadata = MovieMetadata(17, "tt-test", "Canonical", 2025, null, null)
        every { repository.accept(snapshot, identified, metadata) } returns IdentificationOutcome.IDENTIFIED
        val identifier =
            EntryIdentifier(
                IdentificationChat(
                    ChatClient.builder(model),
                    ToolCallingAdvisor.builder(),
                    ObservationRegistry.NOOP,
                    JsonMapper.builder().build(),
                ),
                policy,
                repository,
                JsonMapper.builder().build(),
                TmdbClient(
                    builder,
                    TmdbSettings(URI("https://tmdb.invalid/3/"), "test"),
                    FanartClient(builder, FanartSettings(URI("https://fanart.invalid/v3/"), "test")),
                ),
                mockk<SourceDetailsReader>(),
            )
        assertThat(identifier.identify(command, 1, deadline) {}).isEqualTo(IdentificationOutcome.IDENTIFIED)
        verify(exactly = 1) { repository.accept(snapshot, identified, metadata) }
        assertThat(model.calls).isEqualTo(3)
        server.verify()
    }

    @Test
    fun `reuses existing info-hash identification without calling model or catalog`() {
        val model = ScriptedModel(emptyList())
        val policy =
            IdentificationPolicy(
                "test",
                IDENTIFICATION_PROMPT_VERSION,
                100,
                4,
                16,
                Duration.ofMinutes(10),
                Duration.ofMinutes(30),
                Duration.ofMinutes(2),
                3,
            )
        val scan =
            ScanPolicy(
                100,
                Duration.ofMinutes(10),
                Duration.ofMinutes(30),
                Duration.ofSeconds(60),
                3,
                Duration.ofMinutes(2),
            )
        val scope = ScanScope(ScanRequest(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), scan), 1)
        val command = IdentificationCommand(scope, UUID.randomUUID(), policy)
        val deadline = Instant.now().plusSeconds(60)
        val infoHash = "a".repeat(40)
        val snapshot =
            EntrySnapshot(
                command,
                "source",
                "Interstellar.2014.2160p.REMUX.mkv",
                infoHash,
                50_000_000_000,
                UUID.randomUUID(),
                deadline,
            )
        val cached = CachedHashIdentification(UUID.randomUUID(), "2160p")
        val repository = mockk<IdentificationRepository>()
        every { repository.begin(command, 1, deadline) } returns snapshot
        every { repository.findAcceptedByHash(infoHash, policy.identificationVersion) } returns cached
        every { repository.acceptCached(snapshot, cached) } returns IdentificationOutcome.IDENTIFIED

        val identifier =
            EntryIdentifier(
                IdentificationChat(
                    ChatClient.builder(model),
                    ToolCallingAdvisor.builder(),
                    ObservationRegistry.NOOP,
                    JsonMapper.builder().build(),
                ),
                policy,
                repository,
                JsonMapper.builder().build(),
                mockk(),
                mockk<SourceDetailsReader>(),
            )

        assertThat(identifier.identify(command, 1, deadline) {}).isEqualTo(IdentificationOutcome.IDENTIFIED)
        verify(exactly = 1) { repository.acceptCached(snapshot, cached) }
        assertThat(model.calls).isZero()
    }

    @Test
    fun `pre-filter refuses pure audio, jav codes, and multi-film collections before model call`() {
        assertThat(IdentificationPreFilter.refusalReason("MUSE Simulation Theory [DELUXE] FLAC CD 2018")).isNotNull()
        assertThat(IdentificationPreFilter.refusalReason("PKPD-234.mp4")).isNotNull()
        assertThat(IdentificationPreFilter.refusalReason("The Dirty Harry Collection (1971-1988)")).isNotNull()
        assertThat(IdentificationPreFilter.refusalReason("The Matrix Trilogy 1080p BluRay")).isNotNull()
        // Single films with "Collection" in the edition name or concert videos with video tags must pass through
        assertThat(
            IdentificationPreFilter.refusalReason("Seven.Samurai.1954.Criterion.Collection.1080p.BluRay.mkv"),
        ).isNull()
        assertThat(IdentificationPreFilter.refusalReason("Interstellar.2014.2160p.UHD.BluRay.FLAC.mkv")).isNull()
    }

    private class ScriptedModel(val script: List<Pair<String, String>>) : ChatModel {
        var calls = 0

        override fun getOptions() = ToolCallingChatOptions.builder().build()

        override fun call(prompt: Prompt): ChatResponse {
            val (name, arguments) = script[calls++]
            val call = AssistantMessage.ToolCall(calls.toString(), "function", name, arguments)
            val message =
                AssistantMessage
                    .builder()
                    .content("")
                    .toolCalls(listOf(call))
                    .build()
            return ChatResponse(listOf(Generation(message)))
        }
    }
}
