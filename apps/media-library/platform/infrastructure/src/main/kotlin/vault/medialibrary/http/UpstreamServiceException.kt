package vault.medialibrary.http

/** Only expose public-safe details. Retrying an upstream operation requires an explicit opt-in. */
open class UpstreamServiceException(
    message: String,
    val retryable: Boolean = false,
) : RuntimeException(message)
