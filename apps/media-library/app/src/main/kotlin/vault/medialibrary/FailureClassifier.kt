package vault.medialibrary.failure

import java.time.Clock
import java.time.Duration

enum class FailureCategory(val tag: String) {
    QUOTA_EXHAUSTED("quota_exhausted"),
    RATE_LIMITED("rate_limited"),
    AUTH_FAILED("auth_failed"),
    INVALID_REQUEST("invalid_request"),
    UPSTREAM_UNAVAILABLE("upstream_unavailable"),
    NETWORK_IO("network_io"),
    TRANSIENT("transient"),
    UNKNOWN("unknown"),
}

sealed interface FailureClassification {
    val type: String
    val category: FailureCategory
    val httpStatus: Int?

    data class Retryable(
        override val type: String,
        val retryAfter: Duration? = null,
        override val category: FailureCategory = FailureCategory.TRANSIENT,
        override val httpStatus: Int? = null,
    ) : FailureClassification

    data class NonRetryable(
        override val type: String,
        override val category: FailureCategory = FailureCategory.UNKNOWN,
        override val httpStatus: Int? = null,
    ) : FailureClassification
}

fun interface FailureClassifier {
    fun classify(error: Throwable, clock: Clock): FailureClassification?
}
