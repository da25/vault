package vault.medialibrary

import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.equalTo
import com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath
import com.github.tomakehurst.wiremock.client.WireMock.post
import com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo
import com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig
import com.github.tomakehurst.wiremock.junit5.WireMockExtension
import io.micrometer.observation.ObservationRegistry
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowable
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.ai.chat.client.ChatClient
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor
import org.springframework.ai.chat.prompt.Prompt
import org.springframework.ai.model.openai.autoconfigure.OpenAiChatAutoConfiguration
import org.springframework.ai.model.openai.autoconfigure.OpenAiResponsesChatAutoConfiguration
import org.springframework.ai.openai.OpenAiChatModel
import org.springframework.ai.openai.responses.OpenAiResponsesChatModel
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.Configuration
import tools.jackson.databind.json.JsonMapper
import vault.medialibrary.failure.FailureClassification
import vault.medialibrary.identification.EntrySnapshot
import vault.medialibrary.identification.Identification
import vault.medialibrary.identification.IdentificationPolicy
import vault.medialibrary.identification.IdentificationRejectedException
import vault.medialibrary.identification.UnresolvedReason
import vault.medialibrary.identification.inference.IdentificationChat
import vault.medialibrary.identification.inference.IdentificationTools
import vault.medialibrary.identification.providers.OpenAiFailureClassifier
import vault.medialibrary.identification.providers.OpenAiModelResponseValidator
import vault.medialibrary.identification.providers.PortableModelResponseValidator
import vault.medialibrary.identification.testEntrySnapshot
import java.time.Clock
import java.time.Duration

internal class OpenAiTransportTests {
    @JvmField
    @RegisterExtension
    val server: WireMockExtension = WireMockExtension
        .newInstance()
        .options(wireMockConfig().bindAddress("127.0.0.1").dynamicPort())
        .build()

    private fun runner() = ApplicationContextRunner()
        .withInitializer(ConfigDataApplicationContextInitializer())
        .withConfiguration(
            AutoConfigurations.of(
                OpenAiChatAutoConfiguration::class.java,
                OpenAiResponsesChatAutoConfiguration::class.java,
            ),
        ).withUserConfiguration(ChatProviderConfigurationTests.Tools::class.java, Settings::class.java)
        .withPropertyValues(
            "spring.profiles.active=test",
            "spring.ai.model.chat=openai",
            "spring.ai.openai.api-key=synthetic-openai-key",
            "app.identification.model=gpt-6-luna",
            "spring.ai.openai.base-url=${server.baseUrl()}/v1",
        )

    @Test
    fun `native model sends approved options and exposes token accounting`() {
        server.stubFor(
            post(urlEqualTo("/v1/responses")).willReturn(
                aResponse().withHeader("Content-Type", "application/json").withBody(response("[]")),
            ),
        )
        runner().run { context ->
            assertThat(context)
                .hasNotFailed()
                .hasSingleBean(OpenAiResponsesChatModel::class.java)
                .doesNotHaveBean(OpenAiChatModel::class.java)
            val result = context.getBean(OpenAiResponsesChatModel::class.java).call(Prompt("Synthetic film evidence"))
            assertThat(result.metadata.usage.promptTokens).isEqualTo(100)
            assertThat(result.metadata.usage.completionTokens).isEqualTo(20)
            assertThat(result.metadata.usage.cacheReadInputTokens).isEqualTo(30)
            assertThat(result.metadata.usage.cacheWriteInputTokens).isEqualTo(10)
            server.verify(
                1,
                postRequestedFor(urlEqualTo("/v1/responses"))
                    .withRequestBody(matchingJsonPath("$.model", equalTo("gpt-6-luna")))
                    .withRequestBody(matchingJsonPath("$.store", equalTo("false")))
                    .withRequestBody(matchingJsonPath("$.reasoning.effort", equalTo("low")))
                    .withRequestBody(matchingJsonPath("$.text.verbosity", equalTo("low")))
                    .withRequestBody(matchingJsonPath("$.service_tier", equalTo("default")))
                    .withRequestBody(matchingJsonPath("$.parallel_tool_calls", equalTo("false"))),
            )
        }
    }

    @ParameterizedTest
    @ValueSource(ints = [400, 401, 403, 408, 409, 429, 500, 503])
    fun `SDK makes one HTTP attempt and Temporal classifies a sanitized failure`(status: Int) {
        server.stubFor(
            post(urlEqualTo("/v1/responses")).willReturn(
                aResponse()
                    .withStatus(status)
                    .withHeader("Content-Type", "application/json")
                    .withHeader("Retry-After", "12")
                    .withBody("""{"error":{"message":"PRIVATE_UPSTREAM_BODY","type":"synthetic_error"}}"""),
            ),
        )
        runner().run { context ->
            val classifier = OpenAiFailureClassifier()
            val error =
                catchThrowable { context.getBean(OpenAiResponsesChatModel::class.java).call(Prompt("synthetic")) }
            assertThat(error).isInstanceOf(Exception::class.java)
            val classified = classifier.classify(error, Clock.systemUTC())!!
            if (status in setOf(408, 409, 429, 500, 503)) {
                assertThat(classified).isInstanceOf(FailureClassification.Retryable::class.java)
                assertThat((classified as FailureClassification.Retryable).retryAfter).isEqualTo(
                    Duration.ofSeconds(12),
                )
            } else {
                assertThat(classified).isInstanceOf(FailureClassification.NonRetryable::class.java)
            }
            server.verify(1, postRequestedFor(urlEqualTo("/v1/responses")))
        }
    }

    @Test
    fun `exhausted quota does not retry while a server-side response failure does`() {
        server.stubFor(
            post(urlEqualTo("/v1/responses")).willReturn(
                aResponse()
                    .withStatus(429)
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        """{"error":{"message":"PRIVATE_QUOTA_BODY","code":"credit_balance_exhausted","type":"insufficient_quota"}}""",
                    ),
            ),
        )
        runner().run { context ->
            val classifier = OpenAiFailureClassifier()
            val model = context.getBean(OpenAiResponsesChatModel::class.java)
            val quota = catchThrowable { model.call(Prompt("synthetic")) }
            val rejected = classifier.classify(quota, Clock.systemUTC())
            assertThat(rejected).isInstanceOf(FailureClassification.NonRetryable::class.java)
            assertThat(classifier.classify(IllegalStateException("wrapped", quota), Clock.systemUTC()))
                .isEqualTo(rejected)
            server.resetAll()
            server.stubFor(
                post(urlEqualTo("/v1/responses")).willReturn(
                    aResponse()
                        .withHeader("Content-Type", "application/json")
                        .withBody(
                            response("[]", "failed").replace(
                                "\"output\":[]",
                                "\"output\":[],\"error\":{\"code\":\"server_error\",\"message\":\"PRIVATE_FAILURE\"}",
                            ),
                        ),
                ),
            )
            val failed = catchThrowable { model.call(Prompt("synthetic")) }
            assertThat(classifier.classify(failed, Clock.systemUTC()))
                .isInstanceOf(FailureClassification.Retryable::class.java)
        }
    }

    @Test
    fun `existing tool loop preserves encrypted reasoning call IDs and phase on the next request`() {
        val first = """[
          {"type":"reasoning","id":"rs_synthetic","summary":[],"encrypted_content":"opaque-synthetic"},
          {"type":"message","id":"msg_synthetic","status":"completed","role":"assistant",
           "phase":"commentary","content":[{"type":"output_text","text":"Checking evidence","annotations":[]}]},
          {"type":"function_call","id":"fc_source","status":"completed","call_id":"call_source",
           "name":"source_details","arguments":"{}"}
        ]"""
        val terminal = """[{"type":"function_call","id":"fc_terminal","status":"completed",
          "call_id":"call_terminal","name":"report_unresolved","arguments":"{\"category\":\"AMBIGUOUS\",\"reason\":\"Synthetic ambiguity\"}"}]"""
        server.stubFor(
            post(urlEqualTo("/v1/responses"))
                .inScenario("tools")
                .whenScenarioStateIs("Started")
                .willSetStateTo("source-inspected")
                .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody(response(first))),
        )
        server.stubFor(
            post(urlEqualTo("/v1/responses"))
                .inScenario("tools")
                .whenScenarioStateIs("source-inspected")
                .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody(response(terminal))),
        )
        runner().run { context ->
            val policy = context.getBean(IdentificationPolicy::class.java)
            val mapper = JsonMapper.builder().build()
            val tools =
                IdentificationTools(mapper, mockk(), { mapper.readTree("""{"filename":"Synthetic title"}""") }, {})
            chat(context.getBean(OpenAiResponsesChatModel::class.java), mapper).run(snapshot(policy), tools)
            assertThat(
                tools.decision,
            ).isEqualTo(Identification.Unresolved(UnresolvedReason.AMBIGUOUS, "Synthetic ambiguity"))
            val requests = server.findAll(postRequestedFor(urlEqualTo("/v1/responses")))
            assertThat(requests).hasSize(2)
            val replay = requests
                .map { mapper.readTree(it.bodyAsString) }
                .single { it["input"].any { item -> item.path("type").asString() == "function_call_output" } }
            val items = replay["input"].toList()
            assertThat(items.first { it.path("type").asString() == "reasoning" }["encrypted_content"].asString())
                .isEqualTo("opaque-synthetic")
            assertThat(items.first { it.path("phase").asString() == "commentary" }["role"].asString())
                .isEqualTo("assistant")
            assertThat(items.first { it.path("type").asString() == "function_call_output" }["call_id"].asString())
                .isEqualTo("call_source")
            assertThat(replay["include"].toList().map { it.asString() }).contains("reasoning.encrypted_content")
            assertThat(replay["store"].asBoolean()).isFalse()
        }
    }

    @Test
    fun `incomplete terminal decisions are rejected even when tool arguments are valid`() {
        val terminal = """[{"type":"function_call","id":"fc_terminal","status":"completed",
          "call_id":"call_terminal","name":"report_unresolved","arguments":"{\"category\":\"AMBIGUOUS\",\"reason\":\"Synthetic ambiguity\"}"}]"""
        server.stubFor(
            post(urlEqualTo("/v1/responses")).willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json")
                    .withBody(response(terminal, "incomplete")),
            ),
        )
        runner().run { context ->
            val mapper = JsonMapper.builder().build()
            val tools = IdentificationTools(mapper, mockk(), { error("No source request expected") }, {})
            assertThat(
                catchThrowable {
                    chat(context.getBean(OpenAiResponsesChatModel::class.java), mapper)
                        .run(snapshot(context.getBean(IdentificationPolicy::class.java)), tools)
                },
            ).isInstanceOf(IdentificationRejectedException::class.java)
        }
    }

    private fun chat(model: OpenAiResponsesChatModel, mapper: JsonMapper) = IdentificationChat(
        ChatClient.builder(model),
        ToolCallingAdvisor.builder(),
        ObservationRegistry.NOOP,
        mapper,
        listOf(PortableModelResponseValidator(), OpenAiModelResponseValidator()),
        clock = Clock.systemUTC(),
    )

    private fun snapshot(policy: IdentificationPolicy): EntrySnapshot = testEntrySnapshot(
        policy = policy,
        sourceId = "synthetic",
    )

    private fun response(output: String, status: String = "completed") = """{
      "id":"resp_synthetic","object":"response","created_at":1795737600,"model":"gpt-6-luna",
      "status":"$status","output":$output,
      "incomplete_details":${if (status == "incomplete") {
        "{\"reason\":\"max_output_tokens\"}"
    } else {
        "null"
    }},
      "usage":{"input_tokens":100,"output_tokens":20,"total_tokens":120,
        "input_tokens_details":{"cached_tokens":30,"cache_write_tokens":10},
        "output_tokens_details":{"reasoning_tokens":10}}
    }"""

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(IdentificationPolicy::class)
    class Settings
}
