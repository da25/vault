package vault.medialibrary.connection

import org.springframework.http.HttpStatus
import vault.medialibrary.DomainException
import java.net.URI

private val CONNECTION_BUSY_PROBLEM_TYPE = URI("urn:media-library:connection-busy")
private val CONNECTION_REAUTH_PROBLEM_TYPE = URI("urn:media-library:connection-reauthorization-required")

class ConnectionNotFound : DomainException(HttpStatus.NOT_FOUND, "Connection not found")

class ConnectionBusy :
    DomainException(
        status = HttpStatus.CONFLICT,
        message = "Connection credentials changed or are being refreshed; retry shortly",
        problemType = CONNECTION_BUSY_PROBLEM_TYPE,
        retryAfterSeconds = 1,
    )

class ConnectionReauthorizationRequired :
    DomainException(
        status = HttpStatus.CONFLICT,
        message = "Real-Debrid authorization was rejected; reconnect this account",
        problemType = CONNECTION_REAUTH_PROBLEM_TYPE,
    )
