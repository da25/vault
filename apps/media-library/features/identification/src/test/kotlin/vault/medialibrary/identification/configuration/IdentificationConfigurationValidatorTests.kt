package vault.medialibrary.identification.configuration

import com.google.genai.errors.ApiException
import com.google.genai.errors.GenAiIOException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.ai.google.genai.common.GoogleGenAiThinkingLevel
import org.springframework.ai.model.google.genai.autoconfigure.chat.GoogleGenAiChatProperties
import org.springframework.ai.model.google.genai.autoconfigure.chat.GoogleGenAiConnectionProperties
import org.springframework.ai.model.openai.autoconfigure.OpenAiCommonProperties
import org.springframework.ai.model.openai.autoconfigure.OpenAiResponsesChatProperties
import vault.medialibrary.failure.FailureCategory
import vault.medialibrary.failure.FailureClassification
import vault.medialibrary.identification.IDENTIFICATION_PROMPT_VERSION
import vault.medialibrary.identification.IdentificationPolicy
import vault.medialibrary.identification.providers.GeminiClientProperties
import vault.medialibrary.identification.providers.GeminiConfiguration
import vault.medialibrary.identification.providers.GeminiFailureClassifier
import vault.medialibrary.identification.providers.GeminiServiceTier
import java.net.URI
import java.time.Clock
import java.time.Duration

class IdentificationConfigurationValidatorTests {
    private fun policy() = IdentificationPolicy(
        model = "gemini-3.8-flash",
        promptVersion = IDENTIFICATION_PROMPT_VERSION,
        batchSize = 100,
        concurrency = 4,
        toolCallLimit = 16,
        attemptTimeout = Duration.ofMinutes(10),
        totalTimeout = Duration.ofMinutes(30),
        heartbeatTimeout = Duration.ofMinutes(2),
        maxAttempts = 3,
    )

    private fun geminiProperties(
        timeout: Duration = Duration.ofSeconds(60),
        serviceTier: GeminiServiceTier = GeminiServiceTier.STANDARD,
    ) = GeminiClientProperties(
        baseUrl = URI.create("https://generativelanguage.googleapis.com"),
        requestTimeout = timeout,
        serviceTier = serviceTier,
    )

    private fun validator(
        provider: String = "google-genai",
        googleConnection: GoogleGenAiConnectionProperties =
            GoogleGenAiConnectionProperties().apply {
                isVertexAi = true
                projectId = "vault-prod"
                location = "global"
            },
        googleChat: GoogleGenAiChatProperties =
            GoogleGenAiChatProperties().apply {
                model = "gemini-3.8-flash"
                thinkingLevel = GoogleGenAiThinkingLevel.LOW
            },
        openai: OpenAiCommonProperties = OpenAiCommonProperties(),
        responses: OpenAiResponsesChatProperties = OpenAiResponsesChatProperties(),
        gemini: GeminiClientProperties = geminiProperties(),
    ) = IdentificationConfigurationValidator(
        policy = policy(),
        openai = openai,
        responses = responses,
        googleConnection = googleConnection,
        googleChat = googleChat,
        gemini = gemini,
        provider = provider,
    )

    @Test
    fun `accepts Vertex AI Gemini 3_8 Flash with LOW thinking level`() {
        validator().afterPropertiesSet()
    }

    @Test
    fun `accepts Flex PayGo on Vertex AI global endpoint`() {
        validator(gemini = geminiProperties(serviceTier = GeminiServiceTier.FLEX)).afterPropertiesSet()
    }

    @Test
    fun `rejects Flex PayGo on regional Vertex AI endpoint or direct Gemini API`() {
        val regional =
            GoogleGenAiConnectionProperties().apply {
                isVertexAi = true
                projectId = "vault-prod"
                location = "us-central1"
            }
        assertThatThrownBy {
            validator(
                googleConnection = regional,
                gemini = geminiProperties(serviceTier = GeminiServiceTier.FLEX),
            ).afterPropertiesSet()
        }.isInstanceOf(IdentificationConfigurationException::class.java)
            .hasMessageContaining("location=global")

        val direct =
            GoogleGenAiConnectionProperties().apply {
                isVertexAi = false
                apiKey = "test-key"
            }
        assertThatThrownBy {
            validator(
                googleConnection = direct,
                gemini = geminiProperties(serviceTier = GeminiServiceTier.FLEX),
            ).afterPropertiesSet()
        }.isInstanceOf(IdentificationConfigurationException::class.java)
            .hasMessageContaining("vertex-ai=true")
    }

    @Test
    fun `rejects Gemini 2_5 Flash with thinking-level at startup`() {
        val chat =
            GoogleGenAiChatProperties().apply {
                model = "gemini-2.5-flash"
                thinkingLevel = GoogleGenAiThinkingLevel.LOW
            }
        assertThatThrownBy { validator(googleChat = chat).afterPropertiesSet() }
            .isInstanceOf(IdentificationConfigurationException::class.java)
            .hasMessageContaining("gemini-2.5-flash")
            .hasMessageContaining("thinking-level")
    }

    @Test
    fun `rejects Vertex AI without project-id`() {
        val conn =
            GoogleGenAiConnectionProperties().apply {
                isVertexAi = true
                projectId = ""
                location = "global"
            }
        assertThatThrownBy { validator(googleConnection = conn).afterPropertiesSet() }
            .isInstanceOf(IdentificationConfigurationException::class.java)
            .hasMessageContaining("project-id")
    }

    @Test
    fun `rejects direct Gemini API without api-key`() {
        val conn =
            GoogleGenAiConnectionProperties().apply {
                isVertexAi = false
                apiKey = ""
            }
        assertThatThrownBy { validator(googleConnection = conn).afterPropertiesSet() }
            .isInstanceOf(IdentificationConfigurationException::class.java)
            .hasMessageContaining("api-key")
    }

    @Test
    fun `failure analyzer produces actionable analysis`() {
        val error = IdentificationConfigurationException("bad model", "Set IDENTIFICATION_MODEL=gemini-3.8-flash")
        val analysis = IdentificationConfigurationFailureAnalyzer().analyze(error)
        assertThat(analysis).isNotNull()
        assertThat(analysis!!.description).contains("bad model")
        assertThat(analysis.action).contains("IDENTIFICATION_MODEL=gemini-3.8-flash")
    }

    @Test
    fun `GeminiConfiguration wires Flex PayGo header onto HttpOptions only for Vertex AI FLEX`() {
        val configuration = GeminiConfiguration()
        val vertex =
            GoogleGenAiConnectionProperties().apply {
                isVertexAi = true
                projectId = "vault-prod"
                location = "global"
            }
        val direct =
            GoogleGenAiConnectionProperties().apply {
                isVertexAi = false
                apiKey = "test-key"
            }

        val flexOptions = configuration.buildHttpOptions(vertex, geminiProperties(serviceTier = GeminiServiceTier.FLEX))
        assertThat(flexOptions.headers().orElse(emptyMap()))
            .containsEntry(GeminiConfiguration.VERTEX_SHARED_REQUEST_TYPE_HEADER, "flex")
        assertThat(flexOptions.timeout().orElse(null)).isEqualTo(60_000)

        val standardOptions =
            configuration.buildHttpOptions(vertex, geminiProperties(serviceTier = GeminiServiceTier.STANDARD))
        assertThat(standardOptions.headers().orElse(emptyMap()))
            .doesNotContainKey(GeminiConfiguration.VERTEX_SHARED_REQUEST_TYPE_HEADER)

        val directOptions =
            configuration.buildHttpOptions(direct, geminiProperties(serviceTier = GeminiServiceTier.STANDARD))
        assertThat(directOptions.headers().orElse(emptyMap()))
            .doesNotContainKey(GeminiConfiguration.VERTEX_SHARED_REQUEST_TYPE_HEADER)
        assertThat(directOptions.baseUrl().orElse(null)).isEqualTo("https://generativelanguage.googleapis.com")
    }

    @Test
    fun `GeminiFailureClassifier categorizes rate limits, auth failures, 5xx, and network errors`() {
        val classifier = GeminiFailureClassifier()
        val clock = Clock.systemUTC()

        val rateLimit = classifier.classify(ApiException(429, "RESOURCE_EXHAUSTED", "quota"), clock)
        assertThat(rateLimit).isInstanceOf(FailureClassification.Retryable::class.java)
        assertThat(rateLimit!!.category).isEqualTo(FailureCategory.RATE_LIMITED)
        assertThat(rateLimit.httpStatus).isEqualTo(429)

        val auth = classifier.classify(ApiException(403, "PERMISSION_DENIED", "denied"), clock)
        assertThat(auth).isInstanceOf(FailureClassification.NonRetryable::class.java)
        assertThat(auth!!.category).isEqualTo(FailureCategory.AUTH_FAILED)
        assertThat(auth.httpStatus).isEqualTo(403)

        val unavailable = classifier.classify(ApiException(503, "UNAVAILABLE", "overloaded"), clock)
        assertThat(unavailable).isInstanceOf(FailureClassification.Retryable::class.java)
        assertThat(unavailable!!.category).isEqualTo(FailureCategory.UPSTREAM_UNAVAILABLE)

        val network = classifier.classify(GenAiIOException("socket reset"), clock)
        assertThat(network).isInstanceOf(FailureClassification.Retryable::class.java)
        assertThat(network!!.category).isEqualTo(FailureCategory.NETWORK_IO)
    }
}
