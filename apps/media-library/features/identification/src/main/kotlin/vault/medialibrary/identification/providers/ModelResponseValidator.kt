package vault.medialibrary.identification.providers

import org.springframework.ai.chat.metadata.FinishReasonCategory
import org.springframework.ai.chat.model.ChatResponse
import org.springframework.ai.openai.responses.OpenAiResponsesMetadata
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component
import vault.medialibrary.identification.IdentificationRejectedException

private val REJECTED_FINISH_CATEGORIES =
    setOf(
        FinishReasonCategory.TRUNCATED,
        FinishReasonCategory.FILTERED,
        FinishReasonCategory.OTHER,
    )
private val REJECTED_RESPONSE_STATUSES = setOf("incomplete", "failed")

fun interface ModelResponseValidator {
    fun validate(response: ChatResponse)
}

@Component
class PortableModelResponseValidator : ModelResponseValidator {
    override fun validate(response: ChatResponse) {
        val category = response.result?.metadata?.finishReasonCategory
        if (category in REJECTED_FINISH_CATEGORIES) {
            throw IdentificationRejectedException("Model response did not complete successfully")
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
        if (status in REJECTED_RESPONSE_STATUSES ||
            !metadata?.get<String>(OpenAiResponsesMetadata.REFUSAL).isNullOrBlank()
        ) {
            throw IdentificationRejectedException("Model response did not complete successfully")
        }
    }
}
