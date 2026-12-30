package vault.medialibrary.identification

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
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
import vault.medialibrary.catalog.identity.ExternalMovieId
import vault.medialibrary.identification.evidence.SourceDetailsReader
import vault.medialibrary.identification.inference.IdentificationChat
import vault.medialibrary.identification.persistence.IdentificationRepository
import vault.medialibrary.inventory.ScanPolicy
import vault.medialibrary.inventory.ScanRequest
import vault.medialibrary.inventory.ScanScope
import vault.medialibrary.tmdb.TmdbClient
import vault.medialibrary.tmdb.TmdbProperties
import java.net.URI
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

internal class EntryIdentifierTests {
    private val metrics = SimpleMeterRegistry()

    @Test
    fun `current catalog movie still requires inspection but skips both enrichment requests`() = identify(true)

    @Test
    fun `catalog miss fetches definitive metadata after inspection`() = identify(false)

    private fun identify(current: Boolean) {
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
        if (!current) {
            response(
                "movie/17?api_key=test&append_to_response=videos%2Cimages&include_image_language=en%2Cnull",
                """{"id":17,"title":"Canonical","release_date":"2025-01-01","imdb_id":"tt0000017"}""",
            )
        }
        val model =
            ScriptedModel(
                listOf(
                    "tmdb_search_movie" to """{"query":"Original"}""",
                    "tmdb_movie_details" to """{"tmdbId":17}""",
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
        val snapshot = EntrySnapshot(command, "source", "The.Collection.mkv", "hash", 12, UUID.randomUUID(), deadline)
        val repository = mockk<IdentificationRepository>()
        every { repository.begin(command, 1, deadline) } returns snapshot
        every { repository.tryReuse(snapshot) } returns null
        val identified = Identification.Identified(17, "Title agrees", null)
        every { repository.acceptIfCurrent(snapshot, identified) } returns if (current) {
            IdentificationOutcome.IDENTIFIED
        } else {
            null
        }
        every { repository.accept(snapshot, identified, any()) } returns IdentificationOutcome.IDENTIFIED
        val identifier =
            EntryIdentifier(
                IdentificationChat(
                    ChatClient.builder(model),
                    ToolCallingAdvisor.builder(),
                    ObservationRegistry.NOOP,
                    JsonMapper.builder().build(),
                    clock = Clock.systemUTC(),
                ),
                policy,
                repository,
                JsonMapper.builder().build(),
                TmdbClient(
                    builder,
                    TmdbProperties(URI("https://tmdb.invalid/3/"), "test"),
                ),
                MovieEnrichment { null },
                mockk<SourceDetailsReader>(),
                metrics,
            )
        assertThat(identifier.identify(command, 1, deadline) {}).isEqualTo(IdentificationOutcome.IDENTIFIED)
        verify(exactly = 1) { repository.acceptIfCurrent(snapshot, identified) }
        if (current) {
            verify(exactly = 0) { repository.accept(any(), any(), any()) }
        } else {
            verify(exactly = 1) {
                repository.accept(
                    snapshot,
                    identified,
                    withArg {
                        assertThat(
                            it.identifiers,
                        ).containsExactly(ExternalMovieId.Tmdb(17), ExternalMovieId.Imdb("tt0000017"))
                        assertThat(it.metadata.title).isEqualTo("Canonical")
                        assertThat(it.metadata.releasedDate).isEqualTo(LocalDate.of(2025, 1, 1))
                        assertThat(it.schemaVersion).isEqualTo(policy.metadataVersion)
                    },
                )
            }
        }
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
        val repository = mockk<IdentificationRepository>()
        every { repository.begin(command, 1, deadline) } returns snapshot
        every { repository.tryReuse(snapshot) } returns IdentificationOutcome.IDENTIFIED

        val identifier =
            EntryIdentifier(
                IdentificationChat(
                    ChatClient.builder(model),
                    ToolCallingAdvisor.builder(),
                    ObservationRegistry.NOOP,
                    JsonMapper.builder().build(),
                    clock = Clock.systemUTC(),
                ),
                policy,
                repository,
                JsonMapper.builder().build(),
                mockk(),
                mockk(),
                mockk<SourceDetailsReader>(),
                metrics,
            )

        assertThat(identifier.identify(command, 1, deadline) {}).isEqualTo(IdentificationOutcome.IDENTIFIED)
        verify(exactly = 1) { repository.tryReuse(snapshot) }
        assertThat(model.calls).isZero()
        assertThat(
            metrics
                .get("vault.identification.decisions")
                .tag("path", "same_owner_hash")
                .counter()
                .count(),
        ).isEqualTo(1.0)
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
