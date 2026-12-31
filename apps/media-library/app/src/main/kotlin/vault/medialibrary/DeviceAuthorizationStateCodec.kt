package vault.medialibrary

import org.springframework.stereotype.Component
import java.util.UUID

@Component
class DeviceAuthorizationStateCodec(private val credentials: EncryptedJson) {
    fun decode(bytes: ByteArray, userId: UUID, attemptId: UUID): DeviceAuthorizationState = try {
        credentials.decrypt<DeviceAuthorizationState>(bytes, approvalContext(userId, attemptId))
    } catch (_: UnreadablePayloadException) {
        throw DeviceAuthorizationExpiredException("Authorization could not be read. Start again")
    }
}

fun approvalContext(userId: UUID, attemptId: UUID) = EncryptionContext("real-debrid:approval:$userId:$attemptId")
