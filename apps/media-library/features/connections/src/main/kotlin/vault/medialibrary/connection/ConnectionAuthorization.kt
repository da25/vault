package vault.medialibrary.connection

import io.swagger.v3.oas.annotations.media.DiscriminatorMapping
import io.swagger.v3.oas.annotations.media.Schema
import org.springframework.http.HttpStatus
import vault.medialibrary.DomainException
import vault.medialibrary.jooq.enums.ServiceProvider
import java.net.URI
import java.time.Instant
import java.util.UUID

class AuthorizationNotFound(message: String = "Authorization expired or not found; start again") :
    DomainException(HttpStatus.GONE, message)

enum class ConnectionAuthorizationStatus {
    PENDING,
    COMPLETED,
}

data class DeviceCodeFlow(
    val type: ProviderAuthFlow = ProviderAuthFlow.DEVICE_CODE,
    val userCode: String,
    val verificationUrl: URI,
    val pollIntervalSeconds: Int,
)

@Schema(
    oneOf = [ConnectionAuthorization.Pending::class, ConnectionAuthorization.Completed::class],
    discriminatorProperty = "status",
    discriminatorMapping = [
        DiscriminatorMapping(value = "PENDING", schema = ConnectionAuthorization.Pending::class),
        DiscriminatorMapping(value = "COMPLETED", schema = ConnectionAuthorization.Completed::class),
    ],
)
sealed interface ConnectionAuthorization {
    val id: UUID
    val provider: ServiceProvider
    val status: ConnectionAuthorizationStatus
    val expiresAt: Instant

    data class Pending(
        override val id: UUID,
        override val provider: ServiceProvider,
        override val expiresAt: Instant,
        val flow: DeviceCodeFlow,
    ) : ConnectionAuthorization {
        @get:Schema(allowableValues = ["PENDING"])
        override val status: ConnectionAuthorizationStatus = ConnectionAuthorizationStatus.PENDING
    }

    data class Completed(
        override val id: UUID,
        override val provider: ServiceProvider,
        override val expiresAt: Instant,
        val connectionId: UUID,
    ) : ConnectionAuthorization {
        @get:Schema(allowableValues = ["COMPLETED"])
        override val status: ConnectionAuthorizationStatus = ConnectionAuthorizationStatus.COMPLETED
    }
}
