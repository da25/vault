package vault.medialibrary

open class RealDebridException(
    message: String,
    retryable: Boolean = false,
) : UpstreamServiceException(message, retryable)

class RealDebridAuthorizationException : RealDebridException("Real-Debrid rejected authorization")
