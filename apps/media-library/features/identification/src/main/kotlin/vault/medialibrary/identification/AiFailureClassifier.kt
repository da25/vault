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

enum class AiFailureCategory(val tag: String) {
    QUOTA_EXHAUSTED("quota_exhausted"),
    RATE_LIMITED("rate_limited"),
    AUTH_FAILED("auth_failed"),
    INVALID_REQUEST("invalid_request"),
    UPSTREAM_UNAVAILABLE("upstream_unavailable"),
    NETWORK_IO("network_io"),
    TRANSIENT("transient"),
    UNKNOWN("unknown"),
}

sealed interface AiFailureClassification {
    val type: String
    val category: AiFailureCategory
    val httpStatus: Int?

    data class Retryable(
        override val type: String,
        val retryAfter: Duration? = null,
        override val category: AiFailureCategory = AiFailureCategory.TRANSIENT,
        override val httpStatus: Int? = null,
    ) : AiFailureClassification

    data class NonRetryable(
        override val type: String,
        override val category: AiFailureCategory = AiFailureCategory.UNKNOWN,
        override val httpStatus: Int? = null,
    ) : AiFailureClassification
}

fun interface AiFailureClassifier {
    fun classify(error: Throwable, clock: Clock): AiFailureClassification?
}

@Component
@ConditionalOnProperty(name = ["spring.ai.model.chat"], havingValue = "openai", matchIfMissing = true)
class OpenAiFailureClassifier : AiFailureClassifier {
    override fun classify(error: Throwable, clock: Clock): AiFailureClassification? = when (error) {
        is OpenAIServiceException -> {
            val status = error.statusCode()
            val quotaExhausted =
                error.type().orElse("") == "insufficient_quota" ||
                    error.code().orElse("") in setOf(
                        "insufficient_quota",
                        "billing_hard_limit_reached",
                        "credit_balance_exhausted",
                    )
            if (quotaExhausted) {
                AiFailureClassification.NonRetryable(
                    type = error.javaClass.simpleName,
                    category = AiFailureCategory.QUOTA_EXHAUSTED,
                    httpStatus = status,
                )
            } else if (status == 429) {
                val delay =
                    error
                        .headers()
                        .values("Retry-After")
                        .firstOrNull()
                        ?.let { parseRetryAfter(it, clock) }
                AiFailureClassification.Retryable(
                    type = error.javaClass.simpleName,
                    retryAfter = delay,
                    category = AiFailureCategory.RATE_LIMITED,
                    httpStatus = status,
                )
            } else if (status in setOf(408, 409) || status >= 500) {
                val delay =
                    error
                        .headers()
                        .values("Retry-After")
                        .firstOrNull()
                        ?.let { parseRetryAfter(it, clock) }
                AiFailureClassification.Retryable(
                    type = error.javaClass.simpleName,
                    retryAfter = delay,
                    category = AiFailureCategory.UPSTREAM_UNAVAILABLE,
                    httpStatus = status,
                )
            } else if (status in setOf(401, 403)) {
                AiFailureClassification.NonRetryable(
                    type = error.javaClass.simpleName,
                    category = AiFailureCategory.AUTH_FAILED,
                    httpStatus = status,
                )
            } else {
                AiFailureClassification.NonRetryable(
                    type = error.javaClass.simpleName,
                    category = AiFailureCategory.INVALID_REQUEST,
                    httpStatus = status,
                )
            }
        }

        is OpenAiResponsesException -> {
            when (error.code) {
                "rate_limit_exceeded" -> {
                    AiFailureClassification.Retryable(
                        type = error.javaClass.simpleName,
                        category = AiFailureCategory.RATE_LIMITED,
                    )
                }

                "server_error" -> {
                    AiFailureClassification.Retryable(
                        type = error.javaClass.simpleName,
                        category = AiFailureCategory.UPSTREAM_UNAVAILABLE,
                    )
                }

                "insufficient_quota", "billing_hard_limit_reached", "credit_balance_exhausted" -> {
                    AiFailureClassification.NonRetryable(
                        type = error.javaClass.simpleName,
                        category = AiFailureCategory.QUOTA_EXHAUSTED,
                    )
                }

                else -> {
                    AiFailureClassification.NonRetryable(
                        type = error.javaClass.simpleName,
                        category = AiFailureCategory.INVALID_REQUEST,
                    )
                }
            }
        }

        is OpenAIIoException -> {
            AiFailureClassification.Retryable(
                type = error.javaClass.simpleName,
                category = AiFailureCategory.NETWORK_IO,
            )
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
                val status = cause.code()
                when {
                    status == 429 -> {
                        AiFailureClassification.Retryable(
                            type = cause.javaClass.simpleName,
                            category = AiFailureCategory.RATE_LIMITED,
                            httpStatus = status,
                        )
                    }

                    status in setOf(408, 409) || status in 500..599 -> {
                        AiFailureClassification.Retryable(
                            type = cause.javaClass.simpleName,
                            category = AiFailureCategory.UPSTREAM_UNAVAILABLE,
                            httpStatus = status,
                        )
                    }

                    status in setOf(401, 403) -> {
                        AiFailureClassification.NonRetryable(
                            type = cause.javaClass.simpleName,
                            category = AiFailureCategory.AUTH_FAILED,
                            httpStatus = status,
                        )
                    }

                    else -> {
                        AiFailureClassification.NonRetryable(
                            type = cause.javaClass.simpleName,
                            category = AiFailureCategory.INVALID_REQUEST,
                            httpStatus = status,
                        )
                    }
                }
            }

            is GenAiIOException -> {
                AiFailureClassification.Retryable(
                    type = cause.javaClass.simpleName,
                    category = AiFailureCategory.NETWORK_IO,
                )
            }

            else -> {
                null
            }
        }
    }
}
