package vault.medialibrary.sync

import io.temporal.failure.ApplicationFailure
import org.springframework.ai.retry.TransientAiException
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.dao.TransientDataAccessException
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClientException
import org.springframework.web.client.RestClientResponseException
import vault.medialibrary.DebridProviderFailure
import vault.medialibrary.connection.ConnectionBusy
import vault.medialibrary.identification.AiFailureCategory
import vault.medialibrary.identification.AiFailureClassification
import vault.medialibrary.identification.AiFailureClassifier
import vault.medialibrary.inventory.UnstableInventory
import vault.medialibrary.parseRetryAfter
import java.time.Clock

private const val RETRY_AFTER_HEADER = "Retry-After"
private const val HTTP_TOO_MANY_REQUESTS = 429
private val RETRYABLE_CLIENT_STATUSES = setOf(408, 429)
private val AUTH_FAILURE_STATUSES = setOf(401, 403)

internal data class TranslatedActivityFailure(
    val failure: ApplicationFailure,
    val category: String,
    val retryable: Boolean,
    val httpStatus: Int? = null,
)

/**
 * Translates activity exceptions into sanitized Temporal [ApplicationFailure]s.
 * Raw provider/SQL/model exceptions never become causes or details in persisted Temporal history.
 */
@Component
internal class ActivityFailureTranslator(
    private val classifiers: List<AiFailureClassifier> = emptyList(),
    private val clock: Clock = Clock.systemUTC(),
) {
    fun translate(error: Exception): ApplicationFailure = translateWithDiagnostics(error).failure

    fun translateWithDiagnostics(error: Exception): TranslatedActivityFailure {
        for (classifier in classifiers) {
            val classified = classifier.classify(error, clock)
            if (classified != null) {
                return toTranslatedFailure(classified)
            }
        }
        val classification =
            when (error) {
                is RestClientResponseException -> {
                    val status = error.statusCode.value()
                    val retryable = status in RETRYABLE_CLIENT_STATUSES || error.statusCode.is5xxServerError
                    if (retryable) {
                        val delay =
                            error.responseHeaders
                                ?.getFirst(RETRY_AFTER_HEADER)
                                ?.let { parseRetryAfter(it, clock) }
                        val category =
                            if (status == HTTP_TOO_MANY_REQUESTS) {
                                AiFailureCategory.RATE_LIMITED
                            } else {
                                AiFailureCategory.UPSTREAM_UNAVAILABLE
                            }
                        AiFailureClassification.Retryable(error.javaClass.simpleName, delay, category, status)
                    } else {
                        val category =
                            if (status in AUTH_FAILURE_STATUSES) {
                                AiFailureCategory.AUTH_FAILED
                            } else {
                                AiFailureCategory.INVALID_REQUEST
                            }
                        AiFailureClassification.NonRetryable(error.javaClass.simpleName, category, status)
                    }
                }

                is RestClientException,
                is TransientAiException,
                is TransientDataAccessException,
                is DataAccessResourceFailureException,
                is ConnectionBusy,
                is UnstableInventory,
                is DebridProviderFailure,
                -> {
                    AiFailureClassification.Retryable(
                        error.javaClass.simpleName,
                        category = AiFailureCategory.TRANSIENT,
                    )
                }

                is InterruptedException -> {
                    Thread.currentThread().interrupt()
                    AiFailureClassification.Retryable(
                        error.javaClass.simpleName,
                        category = AiFailureCategory.TRANSIENT,
                    )
                }

                is IllegalArgumentException -> {
                    AiFailureClassification.NonRetryable(
                        error.javaClass.simpleName,
                        category = AiFailureCategory.INVALID_REQUEST,
                    )
                }

                else -> {
                    AiFailureClassification.NonRetryable(
                        error.javaClass.simpleName,
                        category = AiFailureCategory.UNKNOWN,
                    )
                }
            }
        return toTranslatedFailure(classification)
    }

    private fun toTranslatedFailure(classification: AiFailureClassification): TranslatedActivityFailure =
        when (classification) {
            is AiFailureClassification.Retryable -> {
                TranslatedActivityFailure(
                    failure =
                    ApplicationFailure.newFailureWithCauseAndDelay(
                        "Activity temporarily unavailable",
                        classification.type,
                        null,
                        classification.retryAfter,
                    ),
                    category = classification.category.tag,
                    retryable = true,
                    httpStatus = classification.httpStatus,
                )
            }

            is AiFailureClassification.NonRetryable -> {
                TranslatedActivityFailure(
                    failure = ApplicationFailure.newNonRetryableFailure("Activity rejected", classification.type),
                    category = classification.category.tag,
                    retryable = false,
                    httpStatus = classification.httpStatus,
                )
            }
        }
}
