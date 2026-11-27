package vault.medialibrary.identification

import com.google.genai.errors.ApiException
import com.google.genai.errors.GenAiIOException
import com.openai.errors.OpenAIIoException
import com.openai.errors.OpenAIServiceException
import org.springframework.ai.openai.responses.OpenAiResponsesException
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component
import vault.medialibrary.parseRetryAfter
import java.time.Clock
import java.time.Duration

sealed interface AiFailureClassification {
    val type: String

    data class Retryable(
        override val type: String,
        val retryAfter: Duration? = null,
    ) : AiFailureClassification

    data class NonRetryable(override val type: String) : AiFailureClassification
}

fun interface AiFailureClassifier {
    fun classify(error: Throwable, clock: Clock): AiFailureClassification?
}

@Component
@ConditionalOnProperty(name = ["spring.ai.model.chat"], havingValue = "openai", matchIfMissing = true)
class OpenAiFailureClassifier : AiFailureClassifier {
    override fun classify(error: Throwable, clock: Clock): AiFailureClassification? = when (error) {
        is OpenAIServiceException -> {
            val retryable =
                error.type().orElse("") != "insufficient_quota" &&
                    error.code().orElse("") !in setOf(
                        "insufficient_quota",
                        "billing_hard_limit_reached",
                        "credit_balance_exhausted",
                    ) &&
                    (error.statusCode() in setOf(408, 409, 429) || error.statusCode() >= 500)
            if (retryable) {
                val delay =
                    error
                        .headers()
                        .values("Retry-After")
                        .firstOrNull()
                        ?.let { parseRetryAfter(it, clock) }
                AiFailureClassification.Retryable(type = error.javaClass.simpleName, retryAfter = delay)
            } else {
                AiFailureClassification.NonRetryable(type = error.javaClass.simpleName)
            }
        }

        is OpenAiResponsesException -> {
            if (error.code in setOf("server_error", "rate_limit_exceeded")) {
                AiFailureClassification.Retryable(type = error.javaClass.simpleName)
            } else {
                AiFailureClassification.NonRetryable(type = error.javaClass.simpleName)
            }
        }

        is OpenAIIoException -> {
            AiFailureClassification.Retryable(type = error.javaClass.simpleName)
        }

        else -> {
            null
        }
    }
}

@Component
@ConditionalOnProperty(name = ["spring.ai.model.chat"], havingValue = "google-genai")
class GeminiFailureClassifier : AiFailureClassifier {
    override fun classify(error: Throwable, clock: Clock): AiFailureClassification? {
        // Spring AI wraps Google SDK errors; classify the typed cause without retaining private diagnostics.
        val cause =
            generateSequence(error) { it.cause }
                .take(16)
                .firstOrNull { it is ApiException || it is GenAiIOException }
                ?: return null
        return when (cause) {
            is ApiException -> {
                if (cause.code() in setOf(408, 409, 429) || cause.code() in 500..599) {
                    AiFailureClassification.Retryable(type = cause.javaClass.simpleName)
                } else {
                    AiFailureClassification.NonRetryable(type = cause.javaClass.simpleName)
                }
            }

            is GenAiIOException -> {
                AiFailureClassification.Retryable(type = cause.javaClass.simpleName)
            }

            else -> {
                null
            }
        }
    }
}
