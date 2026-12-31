package vault.medialibrary

class SimklUnauthorizedException : UpstreamServiceException("Simkl access token rejected (401)")

class SimklOAuthRejectedException(message: String) : RuntimeException(message)

class SimklRateLimitException(
    message: String,
    val retryAfterSeconds: Long? = null,
) : RuntimeException(message)

class SimklUpstreamException(
    message: String,
    retryable: Boolean = false,
) : UpstreamServiceException(message, retryable)
