package vault.medialibrary.identification

import org.springframework.ai.model.openai.autoconfigure.OpenAiAutoConfigurationUtil.resolveCommonProperties
import org.springframework.ai.model.openai.autoconfigure.OpenAiCommonProperties
import org.springframework.ai.model.openai.autoconfigure.OpenAiResponsesChatProperties
import org.springframework.beans.factory.InitializingBean
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.stereotype.Component

/** Validate the selected provider against Temporal's deadlines, using Spring AI's native connection resolution. */
@Component
@EnableConfigurationProperties(
    OpenAiCommonProperties::class,
    OpenAiResponsesChatProperties::class,
    GeminiClientSettings::class,
)
class IdentificationConfigurationValidator(
    private val policy: IdentificationPolicy,
    private val openai: OpenAiCommonProperties,
    private val responses: OpenAiResponsesChatProperties,
    private val gemini: GeminiClientSettings,
    @Value("\${spring.ai.model.chat}")
    private val provider: String,
) : InitializingBean {
    override fun afterPropertiesSet() {
        require(policy.promptVersion == IDENTIFICATION_PROMPT_VERSION) {
            "app.identification.prompt-version must match $IDENTIFICATION_PROMPT_VERSION"
        }
        if (provider == "openai") {
            val connection = resolveCommonProperties(openai, responses)
            require(!connection.apiKey.isNullOrBlank()) { "spring.ai.openai.api-key must be configured" }
            require(
                !connection.timeout.isNegative && !connection.timeout.isZero &&
                    connection.timeout < policy.heartbeatTimeout,
            ) {
                "OpenAI timeout must be positive and below the identification heartbeat-timeout"
            }
            require(connection.maxRetries == 0) { "OpenAI max-retries must be zero; Temporal owns retries" }
        } else if (provider == "google-genai") {
            require(gemini.requestTimeout < policy.heartbeatTimeout) {
                "Gemini request-timeout must be below the identification heartbeat-timeout"
            }
        }
    }
}
