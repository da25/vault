package vault.medialibrary.authorization

import org.springframework.stereotype.Component
import tools.jackson.databind.exc.InvalidTypeIdException
import vault.medialibrary.credentials.CredentialCodec

@Component
class DeviceAuthorizationStateCodec(private val credentials: CredentialCodec) {
    fun decode(bytes: ByteArray): DeviceAuthorizationState = try {
        credentials.decode(bytes, DeviceAuthorizationState::class.java)
    } catch (_: InvalidTypeIdException) {
        // Unsupported stages require reapproval; never expose secret-bearing Jackson diagnostics.
        throw DeviceAuthorizationExpired("Authorization format changed; cancel this attempt and start again")
    }
}
