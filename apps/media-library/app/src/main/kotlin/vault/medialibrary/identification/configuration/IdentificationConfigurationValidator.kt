package vault.medialibrary.identification.configuration

import org.springframework.ai.model.google.genai.autoconfigure.chat.GoogleGenAiChatProperties
import org.springframework.ai.model.google.genai.autoconfigure.chat.GoogleGenAiConnectionProperties
import org.springframework.ai.model.openai.autoconfigure.OpenAiAutoConfigurationUtil.resolveCommonProperties
import org.springframework.ai.model.openai.autoconfigure.OpenAiCommonProperties
import org.springframework.ai.model.openai.autoconfigure.OpenAiResponsesChatProperties
import org.springframework.beans.factory.InitializingBean
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.diagnostics.AbstractFailureAnalyzer
import org.springframework.boot.diagnostics.FailureAnalysis
import org.springframework.stereotype.Component
import vault.medialibrary.identification.IDENTIFICATION_PROMPT_VERSION
import vault.medialibrary.identification.IdentificationPolicy
import vault.medialibrary.identification.providers.GeminiClientProperties
import vault.medialibrary.identification.providers.GeminiServiceTier

/** Raised at startup when the active AI provider configuration cannot execute safely at runtime. */
class IdentificationConfigurationException(
    message: String,
    val action: String,
) : IllegalStateException(message)

/** Renders actionable startup failure diagnostics instead of a raw Spring bean creation stack trace. */
class IdentificationConfigurationFailureAnalyzer : AbstractFailureAnalyzer<IdentificationConfigurationException>() {
    override fun analyze(rootFailure: Throwable, cause: IdentificationConfigurationException): FailureAnalysis =
        FailureAnalysis(cause.message ?: "Invalid identification AI configuration", cause.action, cause)
}

/** Validate the selected provider against Temporal's deadlines and Spring AI model constraints at startup. */
@Component
@EnableConfigurationProperties(
    OpenAiCommonProperties::class,
    OpenAiResponsesChatProperties::class,
    GoogleGenAiConnectionProperties::class,
    GoogleGenAiChatProperties::class,
    GeminiClientProperties::class,
)
class IdentificationConfigurationValidator(
    private val policy: IdentificationPolicy,
    private val openai: OpenAiCommonProperties,
    private val responses: OpenAiResponsesChatProperties,
    private val googleConnection: GoogleGenAiConnectionProperties,
    private val googleChat: GoogleGenAiChatProperties,
    private val gemini: GeminiClientProperties,
    @Value("\${spring.ai.model.chat}")
    private val provider: String,
) : InitializingBean {
    override fun afterPropertiesSet() {
        if (policy.promptVersion != IDENTIFICATION_PROMPT_VERSION) {
            throw IdentificationConfigurationException(
                message = "app.identification.prompt-version must match $IDENTIFICATION_PROMPT_VERSION",
                action = "Set IDENTIFICATION_PROMPT_VERSION=$IDENTIFICATION_PROMPT_VERSION or remove the override.",
            )
        }
        when (provider) {
            "openai" -> validateOpenAi()

            "google-genai" -> validateGoogleGenAi()

            else -> throw IdentificationConfigurationException(
                message = "spring.ai.model.chat must be openai or google-genai",
                action = "Set APP_AI_PROVIDER to an installed chat provider.",
            )
        }
    }

    private fun validateOpenAi() {
        if (policy.model.substringAfterLast('/').startsWith("gemini-", ignoreCase = true)) {
            throw IdentificationConfigurationException(
                message = "A Gemini identification model cannot be used with the OpenAI provider",
                action = "Change IDENTIFICATION_MODEL or select APP_AI_PROVIDER=google-genai.",
            )
        }
        val connection = resolveCommonProperties(openai, responses)
        if (connection.apiKey.isNullOrBlank()) {
            throw IdentificationConfigurationException(
                message = "spring.ai.openai.api-key must be configured when spring.ai.model.chat=openai",
                action = "Set OPENAI_API_KEY or switch APP_AI_PROVIDER=google-genai.",
            )
        }
        if (connection.timeout.isNegative || connection.timeout.isZero ||
            connection.timeout >= policy.heartbeatTimeout
        ) {
            throw IdentificationConfigurationException(
                message =
                "OpenAI timeout (${connection.timeout}) must be positive and below the " +
                    "identification heartbeat-timeout (${policy.heartbeatTimeout})",
                action = "Lower OPENAI_TIMEOUT below IDENTIFICATION_HEARTBEAT_TIMEOUT.",
            )
        }
        if (connection.maxRetries != 0) {
            throw IdentificationConfigurationException(
                message = "OpenAI max-retries must be zero; Temporal owns retries",
                action = "Set spring.ai.openai.max-retries=0.",
            )
        }
    }

    private fun validateGoogleGenAi() {
        if (gemini.requestTimeout >= policy.heartbeatTimeout) {
            throw IdentificationConfigurationException(
                message =
                "Gemini request-timeout (${gemini.requestTimeout}) must be below the " +
                    "identification heartbeat-timeout (${policy.heartbeatTimeout})",
                action = "Lower GEMINI_REQUEST_TIMEOUT below IDENTIFICATION_HEARTBEAT_TIMEOUT.",
            )
        }
        if (policy.model.substringAfterLast('/').startsWith("gpt-", ignoreCase = true)) {
            throw IdentificationConfigurationException(
                message = "A GPT identification model cannot be used with the Gemini provider",
                action = "Set IDENTIFICATION_MODEL to a Gemini model or select APP_AI_PROVIDER=openai.",
            )
        }
        if (googleConnection.isVertexAi) {
            if (googleConnection.projectId.isNullOrBlank()) {
                throw IdentificationConfigurationException(
                    message = "spring.ai.google.genai.project-id must be configured when vertex-ai=true",
                    action = "Set GOOGLE_CLOUD_PROJECT (or disable vertex-ai and configure GEMINI_API_KEY).",
                )
            }
            if (googleConnection.location.isNullOrBlank()) {
                throw IdentificationConfigurationException(
                    message = "spring.ai.google.genai.location must be configured when vertex-ai=true",
                    action = "Set VERTEX_AI_LOCATION (e.g. global for Gemini 3.x models).",
                )
            }
            if (gemini.serviceTier == GeminiServiceTier.FLEX &&
                !googleConnection.location.equals("global", ignoreCase = true)
            ) {
                throw IdentificationConfigurationException(
                    message = "Vertex AI Flex PayGo requires spring.ai.google.genai.location=global",
                    action = "Set VERTEX_AI_LOCATION=global or switch GEMINI_SERVICE_TIER=standard.",
                )
            }
        } else {
            if (gemini.serviceTier == GeminiServiceTier.FLEX) {
                throw IdentificationConfigurationException(
                    message = "app.gemini.service-tier=flex is only supported with Vertex AI (vertex-ai=true)",
                    action =
                    "Enable GEMINI_VERTEX_AI=true with VERTEX_AI_LOCATION=global, or " +
                        "set GEMINI_SERVICE_TIER=standard.",
                )
            }
            if (googleConnection.apiKey.isNullOrBlank()) {
                throw IdentificationConfigurationException(
                    message = "spring.ai.google.genai.api-key must be configured when vertex-ai=false",
                    action = "Set GEMINI_API_KEY or enable GEMINI_VERTEX_AI=true.",
                )
            }
        }

        val options = googleChat.toOptions()
        val model = options.model.trim()
        if (model.isBlank()) {
            throw IdentificationConfigurationException(
                message =
                "spring.ai.google.genai.chat.model must be configured when " +
                    "spring.ai.model.chat=google-genai",
                action = "Set IDENTIFICATION_MODEL (e.g. gemini-3.8-flash).",
            )
        }
        if (options.thinkingLevel != null && !supportsThinkingLevel(model)) {
            throw IdentificationConfigurationException(
                message =
                "Model '$model' does not support " +
                    "spring.ai.google.genai.chat.thinking-level=${options.thinkingLevel}",
                action =
                "Use a Gemini 3.x model (e.g. IDENTIFICATION_MODEL=gemini-3.8-flash) or " +
                    "unset GEMINI_THINKING_LEVEL (Gemini 2.5 uses thinking-budget instead).",
            )
        }
    }

    private fun supportsThinkingLevel(model: String): Boolean {
        val normalized = model.lowercase().substringAfterLast('/')
        return normalized.startsWith("gemini-3")
    }
}
