package vault.medialibrary.realdebrid.authorization

import com.fasterxml.jackson.annotation.JsonSubTypes
import com.fasterxml.jackson.annotation.JsonTypeInfo
import vault.medialibrary.realdebrid.client.DeviceCode
import vault.medialibrary.realdebrid.client.DeviceCredentials
import vault.medialibrary.realdebrid.client.RealDebridTokens
import java.time.Instant

// Stable persisted stage names are independent of Kotlin class/package names.
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "stage")
@JsonSubTypes(
    JsonSubTypes.Type(value = DeviceAuthorizationState.AwaitingApproval::class, name = "awaiting_approval"),
    JsonSubTypes.Type(value = DeviceAuthorizationState.Approved::class, name = "approved"),
    JsonSubTypes.Type(value = DeviceAuthorizationState.Authorized::class, name = "authorized"),
)
sealed interface DeviceAuthorizationState {
    val device: DeviceCode

    class AwaitingApproval(override val device: DeviceCode) : DeviceAuthorizationState

    class Approved(
        override val device: DeviceCode,
        val credentials: DeviceCredentials,
    ) : DeviceAuthorizationState

    class Authorized(
        override val device: DeviceCode,
        val credentials: DeviceCredentials,
        val tokens: RealDebridTokens,
        val tokensExpireAt: Instant,
    ) : DeviceAuthorizationState
}
