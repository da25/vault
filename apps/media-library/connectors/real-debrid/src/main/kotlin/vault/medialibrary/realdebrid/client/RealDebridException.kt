package vault.medialibrary.realdebrid.client

import vault.medialibrary.http.UpstreamServiceException

open class RealDebridException(
    message: String,
    retryable: Boolean = false,
) : UpstreamServiceException(message, retryable)

class RealDebridAuthorizationException : RealDebridException("Real-Debrid rejected authorization")
