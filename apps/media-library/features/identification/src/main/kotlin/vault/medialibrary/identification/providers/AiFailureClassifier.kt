package vault.medialibrary.identification.providers

import com.google.genai.errors.ApiException
import com.google.genai.errors.GenAiIOException
import com.openai.errors.OpenAIIoException
import com.openai.errors.OpenAIServiceException
import org.springframework.ai.openai.responses.OpenAiResponsesException
import org.springframework.ai.retry.TransientAiException
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.core.annotation.Order
import org.springframework.http.HttpHeaders
import org.springframework.stereotype.Component
import vault.medialibrary.failure.FailureCategory
import vault.medialibrary.failure.FailureClassification
import vault.medialibrary.failure.FailureClassifier
import vault.medialibrary.failure.classifyHttpFailure
import vault.medialibrary.http.parseRetryAfterOrNull
import java.time.Clock

private const val INSUFFICIENT_QUOTA_TYPE = "insufficient_quota"
private const val RATE_LIMIT_EXCEEDED_CODE = "rate_limit_exceeded"
private const val SERVER_ERROR_CODE = "server_error"
private const val MAX_CAUSE_DEPTH = 16
private val QUOTA_EXHAUSTED_CODES =
    setOf("insufficient_quota", "billing_hard_limit_reached", "credit_balance_exhausted")

private fun Throwable.providerCauses(): Sequence<Throwable> = generateSequence(this) { it.cause }.take(MAX_CAUSE_DEPTH)

// Classify SDK exceptions first so wrapped provider errors retain their specific retry rules.
@Component
class SpringAiFailureClassifier : FailureClassifier {
    override fun classify(error: Throwable, clock: Clock): FailureClassification? = if (error is TransientAiException) {
        FailureClassification.Retryable(error.javaClass.simpleName)
    } else {
        null
    }
}

@Component
@Order(0)
@ConditionalOnProperty(name = ["spring.ai.model.chat"], havingValue = "openai", matchIfMissing = true)
class OpenAiFailureClassifier : FailureClassifier {
    override fun classify(error: Throwable, clock: Clock): FailureClassification? =
        error.providerCauses().firstNotNullOfOrNull { classifyCause(it, clock) }

    private fun classifyCause(error: Throwable, clock: Clock): FailureClassification? = when (error) {
        is OpenAIServiceException -> {
            val status = error.statusCode()
            val quotaExhausted =
                error.type().orElse("") == INSUFFICIENT_QUOTA_TYPE ||
                    error.code().orElse("") in QUOTA_EXHAUSTED_CODES
            if (quotaExhausted) {
                FailureClassification.NonRetryable(
                    type = error.javaClass.simpleName,
                    category = FailureCategory.QUOTA_EXHAUSTED,
                    httpStatus = status,
                )
            } else {
                val delay = error
                    .headers()
                    .values(HttpHeaders.RETRY_AFTER)
                    .firstOrNull()
                    ?.let { parseRetryAfterOrNull(it, clock) }
                classifyHttpFailure(error, status, delay, retryConflict = true)
            }
        }

        is OpenAiResponsesException -> {
            when (error.code) {
                RATE_LIMIT_EXCEEDED_CODE -> {
                    FailureClassification.Retryable(
                        type = error.javaClass.simpleName,
                        category = FailureCategory.RATE_LIMITED,
                    )
                }

                SERVER_ERROR_CODE -> {
                    FailureClassification.Retryable(
                        type = error.javaClass.simpleName,
                        category = FailureCategory.UPSTREAM_UNAVAILABLE,
                    )
                }

                in QUOTA_EXHAUSTED_CODES -> {
                    FailureClassification.NonRetryable(
                        type = error.javaClass.simpleName,
                        category = FailureCategory.QUOTA_EXHAUSTED,
                    )
                }

                else -> {
                    FailureClassification.NonRetryable(
                        type = error.javaClass.simpleName,
                        category = FailureCategory.INVALID_REQUEST,
                    )
                }
            }
        }

        is OpenAIIoException -> {
            FailureClassification.Retryable(
                type = error.javaClass.simpleName,
                category = FailureCategory.NETWORK_IO,
            )
        }

        else -> {
            null
        }
    }
}

@Component
@Order(0)
@ConditionalOnProperty(name = ["spring.ai.model.chat"], havingValue = "google-genai")
class GeminiFailureClassifier : FailureClassifier {
    override fun classify(error: Throwable, clock: Clock): FailureClassification? {
        // Spring AI wraps Google SDK errors; classify the typed cause without retaining private diagnostics.
        val cause =
            error
                .providerCauses()
                .firstOrNull { it is ApiException || it is GenAiIOException }
                ?: return null
        return when (cause) {
            is ApiException -> classifyHttpFailure(cause, cause.code(), retryConflict = true)

            is GenAiIOException -> {
                FailureClassification.Retryable(
                    type = cause.javaClass.simpleName,
                    category = FailureCategory.NETWORK_IO,
                )
            }

            else -> {
                null
            }
        }
    }
}
