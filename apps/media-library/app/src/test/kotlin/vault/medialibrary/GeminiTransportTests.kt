package vault.medialibrary

import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.post
import com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo
import com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig
import com.github.tomakehurst.wiremock.junit5.WireMockExtension
import com.github.tomakehurst.wiremock.stubbing.Scenario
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
import org.springframework.ai.google.genai.GoogleGenAiChatModel
import org.springframework.ai.model.google.genai.autoconfigure.chat.GoogleGenAiChatAutoConfiguration
import org.springframework.ai.retry.autoconfigure.SpringAiRetryAutoConfiguration
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import tools.jackson.databind.json.JsonMapper
import vault.medialibrary.failure.FailureClassification
import vault.medialibrary.identification.EntrySnapshot
import vault.medialibrary.identification.Identification
import vault.medialibrary.identification.IdentificationPolicy
import vault.medialibrary.identification.IdentificationRejectedException
import vault.medialibrary.identification.UnresolvedReason
import vault.medialibrary.identification.inference.IdentificationChat
import vault.medialibrary.identification.inference.IdentificationTools
import vault.medialibrary.identification.providers.GeminiConfiguration
import vault.medialibrary.identification.providers.GeminiFailureClassifier
import vault.medialibrary.identification.testEntrySnapshot
import java.time.Clock

internal class GeminiTransportTests {
    @JvmField
    @RegisterExtension
    val server: WireMockExtension = WireMockExtension
        .newInstance()
        .options(wireMockConfig().bindAddress("127.0.0.1").dynamicPort())
        .build()

    private val endpoint = "/v1beta/models/synthetic-gemini-model:generateContent"
    private val mapper = JsonMapper.builder().build()

    private fun runner() = ApplicationContextRunner()
        .withInitializer(ConfigDataApplicationContextInitializer())
        .withConfiguration(
            AutoConfigurations.of(
                SpringAiRetryAutoConfiguration::class.java,
                GoogleGenAiChatAutoConfiguration::class.java,
            ),
        ).withUserConfiguration(GeminiConfiguration::class.java, ChatProviderConfigurationTests.Tools::class.java)
        .withPropertyValues(
            "spring.profiles.active=test",
            "spring.ai.model.chat=google-genai",
            "spring.ai.google.genai.api-key=synthetic-gemini-key",
            "app.identification.model=synthetic-gemini-model",
            "app.gemini.base-url=${server.baseUrl()}",
        )

    @ParameterizedTest
    @ValueSource(ints = [400, 401, 403, 408, 409, 429, 500, 503])
    fun `SDK and Spring do not retry and Temporal receives only a safe failure category`(status: Int) {
        server.stubFor(
            post(urlEqualTo(endpoint)).willReturn(
                aResponse()
                    .withStatus(status)
                    .withHeader("Content-Type", "application/json")
                    .withBody("""{"error":{"code":$status,"status":"SYNTHETIC","message":"PRIVATE_GOOGLE_BODY"}}"""),
            ),
        )
        runner().run { context ->
            assertThat(context).hasNotFailed()
            val classifier = GeminiFailureClassifier()
            val error = catchThrowable {
                context.getBean(GoogleGenAiChatModel::class.java).call(Prompt("Synthetic evidence"))
            }
            assertThat(error).isInstanceOf(Exception::class.java)
            val classified = classifier.classify(error, Clock.systemUTC())!!
            if (status in setOf(408, 409, 429, 500, 503)) {
                assertThat(classified).isInstanceOf(FailureClassification.Retryable::class.java)
            } else {
                assertThat(classified).isInstanceOf(FailureClassification.NonRetryable::class.java)
            }
            server.verify(1, postRequestedFor(urlEqualTo(endpoint)))
        }
    }

    @Test
    fun `a stalled SDK request times out once and remains retryable through Temporal`() {
        server.stubFor(
            post(urlEqualTo(endpoint)).willReturn(
                aResponse().withFixedDelay(2000).withHeader("Content-Type", "application/json").withBody("{}"),
            ),
        )
        runner().withPropertyValues("app.gemini.request-timeout=200ms").run { context ->
            assertThat(context).hasNotFailed()
            val classifier = GeminiFailureClassifier()
            val error = catchThrowable {
                context.getBean(GoogleGenAiChatModel::class.java).call(Prompt("Synthetic evidence"))
            }
            assertThat(error).isInstanceOf(Exception::class.java)
            assertThat(classifier.classify(error, Clock.systemUTC()))
                .isInstanceOf(FailureClassification.Retryable::class.java)
            server.verify(1, postRequestedFor(urlEqualTo(endpoint)))
        }
    }

    @Test
    fun `the SDK never follows redirects carrying the Gemini key`() {
        server.stubFor(
            post(urlEqualTo(endpoint)).willReturn(
                aResponse().withStatus(302).withHeader("Location", "${server.baseUrl()}/redirect-target"),
            ),
        )
        runner().run { context ->
            assertThat(
                catchThrowable {
                    context.getBean(GoogleGenAiChatModel::class.java).call(Prompt("Synthetic evidence"))
                },
            ).isNotNull()
            server.verify(0, postRequestedFor(urlEqualTo("/redirect-target")))
        }
    }

    @Test
    fun `the native tool loop replays thought signatures and uses the existing terminal tool`() {
        server.stubFor(
            post(urlEqualTo(endpoint))
                .inScenario("gemini-tools")
                .whenScenarioStateIs(Scenario.STARTED)
                .willSetStateTo("source-inspected")
                .willReturn(
                    aResponse()
                        .withHeader("Content-Type", "application/json")
                        .withBody(response("source_details", "{}", signature = "c3ludGhldGljLXNpZw==")),
                ),
        )
        server.stubFor(
            post(urlEqualTo(endpoint))
                .inScenario("gemini-tools")
                .whenScenarioStateIs("source-inspected")
                .willReturn(
                    aResponse()
                        .withHeader("Content-Type", "application/json")
                        .withBody(response("report_unresolved", ambiguousDecision)),
                ),
        )
        runner().run { context ->
            val tools = tools()
            chat(context.getBean(GoogleGenAiChatModel::class.java))
                .run(snapshot(context.getBean(IdentificationPolicy::class.java)), tools)
            assertThat(
                tools.decision,
            ).isEqualTo(Identification.Unresolved(UnresolvedReason.AMBIGUOUS, "Synthetic ambiguity"))
            val requests = server.findAll(postRequestedFor(urlEqualTo(endpoint)))
            assertThat(requests).hasSize(2)
            assertThat(requests.map { it.getHeader("x-goog-api-key") }).containsOnly("synthetic-gemini-key")
            val replayedParts = requests.flatMap {
                mapper.readTree(it.bodyAsString)["contents"].flatMap { content -> content["parts"].toList() }
            }
            assertThat(replayedParts.any { it.path("thoughtSignature").asString() == "c3ludGhldGljLXNpZw==" }).isTrue()
            assertThat(replayedParts.any { it.has("functionResponse") }).isTrue()
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["MAX_TOKENS", "SAFETY", "MALFORMED_FUNCTION_CALL", "UNKNOWN_FUTURE_REASON"])
    fun `blocked truncated and malformed terminal responses cannot be accepted`(reason: String) {
        server.stubFor(
            post(urlEqualTo(endpoint)).willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json")
                    .withBody(response("report_unresolved", ambiguousDecision, reason)),
            ),
        )
        runner().run { context ->
            val tools = tools()
            val error = catchThrowable {
                chat(context.getBean(GoogleGenAiChatModel::class.java))
                    .run(snapshot(context.getBean(IdentificationPolicy::class.java)), tools)
            }
            assertThat(error).isInstanceOf(IdentificationRejectedException::class.java)
            assertThat(tools.decision).isNull()
        }
    }

    private fun tools() = IdentificationTools(
        mapper,
        mockk(),
        { mapper.readTree("""{"filename":"Synthetic title"}""") },
        {},
    )

    private fun chat(model: GoogleGenAiChatModel) = IdentificationChat(
        ChatClient.builder(model),
        ToolCallingAdvisor.builder(),
        ObservationRegistry.NOOP,
        mapper,
        clock = Clock.systemUTC(),
    )

    private fun snapshot(policy: IdentificationPolicy): EntrySnapshot = testEntrySnapshot(
        policy = policy,
        hash = "hash",
        sizeBytes = 12,
    )

    private val ambiguousDecision = """{"category":"AMBIGUOUS","reason":"Synthetic ambiguity"}"""

    private fun response(name: String, arguments: String, reason: String = "STOP", signature: String? = null): String {
        val part =
            mutableMapOf<String, Any>("functionCall" to mapOf("name" to name, "args" to mapper.readTree(arguments)))
        if (signature != null) {
            part["thoughtSignature"] = signature
        }
        return mapper.writeValueAsString(
            mapOf(
                "candidates" to listOf(
                    mapOf("content" to mapOf("role" to "model", "parts" to listOf(part)), "finishReason" to reason),
                ),
                "modelVersion" to "synthetic-gemini-model",
            ),
        )
    }
}
