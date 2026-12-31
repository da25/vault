package vault.medialibrary.identification.inference

import io.micrometer.observation.Observation
import io.micrometer.observation.ObservationHandler
import io.micrometer.observation.ObservationRegistry
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.ai.chat.client.ChatClient
import org.springframework.ai.chat.client.ChatClientBuilderCustomizer
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor
import org.springframework.ai.chat.messages.AssistantMessage
import org.springframework.ai.chat.model.ChatModel
import org.springframework.ai.chat.model.ChatResponse
import org.springframework.ai.chat.model.Generation
import org.springframework.ai.chat.prompt.Prompt
import org.springframework.ai.model.chat.client.autoconfigure.ChatClientAutoConfiguration
import org.springframework.ai.model.tool.ToolCallingChatOptions
import org.springframework.ai.model.tool.autoconfigure.ToolCallingAutoConfiguration
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.web.client.RestClient
import tools.jackson.databind.json.JsonMapper
import vault.medialibrary.identification.EntrySnapshot
import vault.medialibrary.identification.IDENTIFICATION_PROMPT_VERSION
import vault.medialibrary.identification.Identification
import vault.medialibrary.identification.IdentificationCommand
import vault.medialibrary.identification.IdentificationPolicy
import vault.medialibrary.identification.IdentificationRejectedException
import vault.medialibrary.identification.UnresolvedReason
import vault.medialibrary.inventory.ScanPolicy
import vault.medialibrary.inventory.ScanRequest
import vault.medialibrary.inventory.ScanScope
import vault.medialibrary.tmdb.TmdbClient
import vault.medialibrary.tmdb.TmdbProperties
import java.net.URI
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.function.Supplier
import kotlin.test.assertFailsWith

internal class IdentificationChatTests {
    private val mapper = JsonMapper.builder().build()
    private val tmdb =
        TmdbClient(
            RestClient.builder(),
            TmdbProperties(URI("https://unused.invalid/"), "synthetic"),
        )

    @Test
    fun `configured client customizers observations and direct terminal result survive per-attempt cloning`() {
        val received = mutableListOf<Prompt>()
        val observed = mutableListOf<String?>()
        val registry = ObservationRegistry.create()
        registry.observationConfig().observationHandler(
            object : ObservationHandler<Observation.Context> {
                override fun supportsContext(context: Observation.Context): Boolean = true

                override fun onStart(context: Observation.Context) {
                    observed.add(context.name)
                }
            },
        )
        val model =
            model {
                received.add(it)
                "report_unresolved" to """{"category":"MULTIPLE_MOVIES","reason":"Multiple works"}"""
            }
        ApplicationContextRunner()
            .withConfiguration(
                AutoConfigurations.of(
                    ToolCallingAutoConfiguration::class.java,
                    ChatClientAutoConfiguration::class.java,
                ),
            ).withBean(ChatModel::class.java, Supplier { model })
            .withBean(ObservationRegistry::class.java, Supplier { registry })
            .withBean(
                ChatClientBuilderCustomizer::class.java,
                Supplier {
                    ChatClientBuilderCustomizer { builder ->
                        builder.defaultOptions(ToolCallingChatOptions.builder().temperature(0.25))
                    }
                },
            ).withBean(JsonMapper::class.java, Supplier { mapper })
            .withBean(Clock::class.java, Supplier { Clock.systemUTC() })
            .withUserConfiguration(IdentificationChat::class.java)
            .run { context ->
                assertThat(context).hasNotFailed()
                val chat = context.getBean(IdentificationChat::class.java)
                repeat(2) {
                    val tools = tools()
                    chat.run(entry(), tools)
                    assertThat(
                        tools.decision,
                    ).isEqualTo(Identification.Unresolved(UnresolvedReason.MULTIPLE_MOVIES, "Multiple works"))
                }
                // Exactly one model call per terminal decision, with no duplicate tool-loop advisor.
                assertThat(received).hasSize(2)
                assertThat(received.map { it.options!!.temperature }).containsOnly(0.25)
                assertThat(observed).contains("spring.ai.chat.client", "spring.ai.tool")
            }
    }

    @Test
    fun `an endless tool requester is bounded by the captured per-attempt policy`() {
        var calls = 0
        var sources = 0
        val model =
            model {
                calls++
                "source_details" to "{}"
            }
        val tools =
            IdentificationTools(mapper, tmdb, {
                sources++
                mapper.readTree("{}")
            }, {})
        val chat =
            IdentificationChat(
                ChatClient.builder(model),
                ToolCallingAdvisor.builder(),
                ObservationRegistry.NOOP,
                mapper,
                clock = Clock.systemUTC(),
            )
        assertFailsWith<IdentificationRejectedException> { chat.run(entry(limit = 2), tools) }
        assertThat(sources).isEqualTo(1)
        assertThat(calls).isEqualTo(3)
        assertThat(tools.decision).isNull()
    }

    @Test
    fun `a limit breach after a terminal tool still rejects the partial decision`() {
        val model =
            object : ChatModel {
                override fun getOptions() = ToolCallingChatOptions.builder().build()

                override fun call(prompt: Prompt): ChatResponse {
                    val calls =
                        listOf(
                            AssistantMessage.ToolCall(
                                "terminal",
                                "function",
                                "report_unresolved",
                                """{"category":"AMBIGUOUS","reason":"Insufficient evidence"}""",
                            ),
                            AssistantMessage.ToolCall("extra", "function", "source_details", "{}"),
                        )
                    val message =
                        AssistantMessage
                            .builder()
                            .content("")
                            .toolCalls(calls)
                            .build()
                    return ChatResponse(listOf(Generation(message)))
                }
            }
        val tools = tools()
        val chat =
            IdentificationChat(
                ChatClient.builder(model),
                ToolCallingAdvisor.builder(),
                ObservationRegistry.NOOP,
                mapper,
                clock = Clock.systemUTC(),
            )
        assertFailsWith<IdentificationRejectedException> { chat.run(entry(limit = 1), tools) }
        assertThat(
            tools.decision,
        ).isEqualTo(Identification.Unresolved(UnresolvedReason.AMBIGUOUS, "Insufficient evidence"))
    }

    private fun tools() = IdentificationTools(mapper, tmdb, { error("No source call expected") }, {})

    private fun model(answer: (Prompt) -> Pair<String, String>): ChatModel = object : ChatModel {
        override fun getOptions() = ToolCallingChatOptions.builder().build()

        override fun call(prompt: Prompt): ChatResponse {
            val (name, arguments) = answer(prompt)
            val tool = AssistantMessage.ToolCall("synthetic-call", "function", name, arguments)
            val message =
                AssistantMessage
                    .builder()
                    .content("")
                    .toolCalls(listOf(tool))
                    .build()
            return ChatResponse(listOf(Generation(message)))
        }
    }

    private fun entry(limit: Int = 4): EntrySnapshot {
        val policy =
            IdentificationPolicy(
                "synthetic-model",
                IDENTIFICATION_PROMPT_VERSION,
                100,
                4,
                limit,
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
        return EntrySnapshot(
            IdentificationCommand(scope, UUID.randomUUID(), policy),
            "synthetic-source",
            "Original name",
            "synthetic-hash",
            12,
            UUID.randomUUID(),
            Instant.now().plusSeconds(60),
        )
    }
}
