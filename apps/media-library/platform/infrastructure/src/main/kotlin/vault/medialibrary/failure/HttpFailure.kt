package vault.medialibrary.failure

import java.time.Duration

/** Classify only after the provider has handled its specific errors, such as exhausted credit. */
fun classifyHttpFailure(
    error: Throwable,
    status: Int,
    retryAfter: Duration? = null,
    retryConflict: Boolean = false,
): FailureClassification {
    val type = error.javaClass.simpleName
    return when {
        status == 429 -> FailureClassification.Retryable(type, retryAfter, FailureCategory.RATE_LIMITED, status)

        status == 408 || (status == 409 && retryConflict) || status in 500..599 ->
            FailureClassification.Retryable(type, retryAfter, FailureCategory.UPSTREAM_UNAVAILABLE, status)

        status == 401 || status == 403 ->
            FailureClassification.NonRetryable(type, FailureCategory.AUTH_FAILED, status)

        else -> FailureClassification.NonRetryable(type, FailureCategory.INVALID_REQUEST, status)
    }
}
