package vault.medialibrary.simkl.authorization

class SimklTokenResponse(
    val accessToken: String,
    val refreshToken: String,
    val expiresInSeconds: Long,
    val scope: String,
)

class SimklDeviceCodeResponse(
    val deviceCode: String,
    val userCode: String,
    val verificationUriComplete: String,
    val expiresInSeconds: Long,
    val intervalSeconds: Int,
)

sealed interface SimklDevicePollResult {
    class Approved(val tokens: SimklTokenResponse) : SimklDevicePollResult

    data object Pending : SimklDevicePollResult

    data object SlowDown : SimklDevicePollResult

    data object Expired : SimklDevicePollResult

    data object Denied : SimklDevicePollResult
}
