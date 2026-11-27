package vault.medialibrary.sync

import io.temporal.failure.ApplicationFailure
import org.springframework.ai.retry.TransientAiException
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.dao.TransientDataAccessException
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClientException
import org.springframework.web.client.RestClientResponseException
import vault.medialibrary.connection.ConnectionBusy
import vault.medialibrary.identification.AiFailureClassification
import vault.medialibrary.identification.AiFailureClassifier
import vault.medialibrary.inventory.UnstableInventory
import vault.medialibrary.parseRetryAfter
import vault.medialibrary.provider.DebridProviderFailure
import java.time.Clock

/**
 * Translates activity exceptions into sanitized Temporal [ApplicationFailure]s.
 * Raw provider/SQL/model exceptions never become causes or details in persisted Temporal history.
 */
@Component
internal class ActivityFailureTranslator(
    private val classifiers: List<AiFailureClassifier> = emptyList(),
    private val clock: Clock = Clock.systemUTC(),
) {
    fun translate(error: Exception): ApplicationFailure {
        for (classifier in classifiers) {
            val classified = classifier.classify(error, clock)
            if (classified != null) {
                return toApplicationFailure(classified)
            }
        }
        val classification =
            when (error) {
                is RestClientResponseException -> {
                    val retryable = error.statusCode.value() in setOf(408, 429) || error.statusCode.is5xxServerError
                    if (retryable) {
                        val delay = error.responseHeaders?.getFirst("Retry-After")?.let { parseRetryAfter(it, clock) }
                        AiFailureClassification.Retryable(error.javaClass.simpleName, delay)
                    } else {
                        AiFailureClassification.NonRetryable(error.javaClass.simpleName)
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
                    AiFailureClassification.Retryable(error.javaClass.simpleName)
                }

                is InterruptedException -> {
                    Thread.currentThread().interrupt()
                    AiFailureClassification.Retryable(error.javaClass.simpleName)
                }

                else -> {
                    AiFailureClassification.NonRetryable(error.javaClass.simpleName)
                }
            }
        return toApplicationFailure(classification)
    }

    private fun toApplicationFailure(classification: AiFailureClassification): ApplicationFailure =
        when (classification) {
            is AiFailureClassification.Retryable -> {
                ApplicationFailure.newFailureWithCauseAndDelay(
                    "Activity temporarily unavailable",
                    classification.type,
                    null,
                    classification.retryAfter,
                )
            }

            is AiFailureClassification.NonRetryable -> {
                ApplicationFailure.newNonRetryableFailure("Activity rejected", classification.type)
            }
        }
}
