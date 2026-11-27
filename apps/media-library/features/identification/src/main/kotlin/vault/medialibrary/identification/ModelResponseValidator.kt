package vault.medialibrary.identification

import org.springframework.ai.chat.metadata.FinishReasonCategory
import org.springframework.ai.chat.model.ChatResponse
import org.springframework.ai.openai.responses.OpenAiResponsesMetadata
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component

fun interface ModelResponseValidator {
    fun validate(response: ChatResponse)
}

@Component
class PortableModelResponseValidator : ModelResponseValidator {
    override fun validate(response: ChatResponse) {
        val category = response.result?.metadata?.finishReasonCategory
        if (category in setOf(
                FinishReasonCategory.TRUNCATED,
                FinishReasonCategory.FILTERED,
                FinishReasonCategory.OTHER,
            )
        ) {
            throw IdentificationRejected("Model response did not complete successfully")
        }
    }
}

@Component
@ConditionalOnProperty(name = ["spring.ai.model.chat"], havingValue = "openai", matchIfMissing = true)
class OpenAiModelResponseValidator : ModelResponseValidator {
    override fun validate(response: ChatResponse) {
        val metadata = response.result?.metadata
        val status = response.metadata.get<String>(OpenAiResponsesMetadata.STATUS)
            ?: metadata?.get<String>(OpenAiResponsesMetadata.STATUS)
        if (status in setOf("incomplete", "failed") ||
            !metadata?.get<String>(OpenAiResponsesMetadata.REFUSAL).isNullOrBlank()
        ) {
            throw IdentificationRejected("Model response did not complete successfully")
        }
    }
}
