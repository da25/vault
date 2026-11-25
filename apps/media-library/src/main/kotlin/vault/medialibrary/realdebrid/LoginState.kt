package vault.medialibrary.realdebrid

import com.fasterxml.jackson.annotation.JsonSubTypes
import com.fasterxml.jackson.annotation.JsonTypeInfo
import java.time.Instant

// Stable persisted stage names are independent of Kotlin class/package names.
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "stage")
@JsonSubTypes(
    JsonSubTypes.Type(value = AwaitingApproval::class, name = "awaiting_approval"),
    JsonSubTypes.Type(value = Approved::class, name = "approved"),
    JsonSubTypes.Type(value = Authorized::class, name = "authorized")
)
sealed interface LoginState {
    val device: DeviceCode
}

class AwaitingApproval(override val device: DeviceCode) : LoginState
class Approved(override val device: DeviceCode, val credentials: DeviceCredentials) : LoginState
class Authorized(
    override val device: DeviceCode,
    val credentials: DeviceCredentials,
    val tokens: Tokens,
    val tokensExpireAt: Instant
) : LoginState
