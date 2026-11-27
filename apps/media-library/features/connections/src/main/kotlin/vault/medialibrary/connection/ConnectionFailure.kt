package vault.medialibrary.connection

import org.springframework.http.HttpStatus
import vault.medialibrary.DomainException
import java.net.URI

class ConnectionNotFound : DomainException(HttpStatus.NOT_FOUND, "Connection not found")

class ConnectionBusy :
    DomainException(
        status = HttpStatus.CONFLICT,
        message = "Connection credentials changed or are being refreshed; retry shortly",
        problemType = URI("urn:media-library:connection-busy"),
        retryAfterSeconds = 1,
    )

class ConnectionReauthorizationRequired :
    DomainException(
        status = HttpStatus.CONFLICT,
        message = "Real-Debrid authorization was rejected; reconnect this account",
        problemType = URI("urn:media-library:connection-reauthorization-required"),
    )
