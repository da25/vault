package vault.medialibrary.sync.temporal

import io.temporal.failure.ApplicationFailure
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.dao.TransientDataAccessException
import org.springframework.http.HttpHeaders
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClientException
import org.springframework.web.client.RestClientResponseException
import vault.medialibrary.connection.ConnectionBusyException
import vault.medialibrary.connection.ConnectionReauthorizationRequiredException
import vault.medialibrary.failure.FailureCategory
import vault.medialibrary.failure.FailureClassification
import vault.medialibrary.failure.FailureClassifier
import vault.medialibrary.failure.classifyHttpFailure
import vault.medialibrary.http.UpstreamServiceException
import vault.medialibrary.http.parseRetryAfterOrNull
import vault.medialibrary.inventory.UnstableInventoryException
import java.time.Clock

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
    private val classifiers: List<FailureClassifier> = emptyList(),
    private val clock: Clock,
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
                is RestClientResponseException -> classifyHttpFailure(
                    error,
                    error.statusCode.value(),
                    error.responseHeaders?.getFirst(HttpHeaders.RETRY_AFTER)?.let { parseRetryAfterOrNull(it, clock) },
                )

                is ConnectionReauthorizationRequiredException ->
                    FailureClassification.NonRetryable(error.javaClass.simpleName, FailureCategory.AUTH_FAILED)

                is UpstreamServiceException -> if (error.retryable) {
                    FailureClassification.Retryable(
                        error.javaClass.simpleName,
                        category = FailureCategory.UPSTREAM_UNAVAILABLE,
                    )
                } else {
                    FailureClassification.NonRetryable(error.javaClass.simpleName, FailureCategory.UNKNOWN)
                }

                is RestClientException,
                is TransientDataAccessException,
                is DataAccessResourceFailureException,
                is ConnectionBusyException,
                is UnstableInventoryException,
                -> {
                    FailureClassification.Retryable(
                        error.javaClass.simpleName,
                        category = FailureCategory.TRANSIENT,
                    )
                }

                is InterruptedException -> {
                    Thread.currentThread().interrupt()
                    FailureClassification.Retryable(
                        error.javaClass.simpleName,
                        category = FailureCategory.TRANSIENT,
                    )
                }

                is IllegalArgumentException -> {
                    FailureClassification.NonRetryable(
                        error.javaClass.simpleName,
                        category = FailureCategory.INVALID_REQUEST,
                    )
                }

                else -> {
                    FailureClassification.NonRetryable(
                        error.javaClass.simpleName,
                        category = FailureCategory.UNKNOWN,
                    )
                }
            }
        return toTranslatedFailure(classification)
    }

    private fun toTranslatedFailure(classification: FailureClassification): TranslatedActivityFailure =
        when (classification) {
            is FailureClassification.Retryable -> {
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

            is FailureClassification.NonRetryable -> {
                TranslatedActivityFailure(
                    failure = ApplicationFailure.newNonRetryableFailure("Activity rejected", classification.type),
                    category = classification.category.tag,
                    retryable = false,
                    httpStatus = classification.httpStatus,
                )
            }
        }
}
