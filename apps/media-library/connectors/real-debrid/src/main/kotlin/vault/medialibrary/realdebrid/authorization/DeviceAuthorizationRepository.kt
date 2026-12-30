package vault.medialibrary.realdebrid.authorization

import org.springframework.stereotype.Repository
import vault.medialibrary.connection.AuthorizedAccount
import vault.medialibrary.connection.authorization.AccountAuthorizationRepository
import vault.medialibrary.connection.authorization.AuthorizationAttempt
import vault.medialibrary.crypto.EncryptedJson
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.realdebrid.authorization.DeviceAuthorizationState.AwaitingApproval
import vault.medialibrary.realdebrid.client.DeviceCode
import java.time.Instant
import java.util.UUID
import kotlin.uuid.Uuid
import kotlin.uuid.toJavaUuid

sealed interface DeviceAuthorizationAttempt {
    val id: UUID
    val userId: UUID
    val expiresAt: Instant
    val interval: Int

    class Pending(
        override val id: UUID,
        override val userId: UUID,
        val state: ByteArray,
        override val expiresAt: Instant,
        override val interval: Int,
    ) : DeviceAuthorizationAttempt

    class Completed(
        override val id: UUID,
        override val userId: UUID,
        override val expiresAt: Instant,
        override val interval: Int,
        val connectionId: UUID,
    ) : DeviceAuthorizationAttempt
}

class ClaimedDeviceAuthorizationAttempt(
    val id: UUID,
    val userId: UUID,
    val state: ByteArray,
    val expiresAt: Instant,
    val interval: Int,
    val leaseId: UUID,
    val target: AuthorizedAccount? = null,
)

/** Real-Debrid facade over the shared [AccountAuthorizationRepository]. */
@Repository
class DeviceAuthorizationRepository(
    private val authorizations: AccountAuthorizationRepository,
    private val codec: EncryptedJson,
    private val settings: DeviceAuthorizationProperties,
) {
    fun find(id: UUID, userId: UUID): DeviceAuthorizationAttempt? = authorizations
        .find(ServiceProvider.real_debrid, userId, id)
        ?.let(::attempt)

    fun cancel(id: UUID, userId: UUID): Boolean = authorizations.cancel(ServiceProvider.real_debrid, userId, id)

    fun create(
        device: DeviceCode,
        userId: UUID,
        target: AuthorizedAccount? = null,
    ): DeviceAuthorizationAttempt.Pending {
        val attemptId = Uuid.generateV7().toJavaUuid()
        return pendingAttempt(
            authorizations.create(
                attemptId = attemptId,
                provider = ServiceProvider.real_debrid,
                userId = userId,
                encryptedState = codec.encrypt(AwaitingApproval(device), approvalContext(userId, attemptId)),
                expiresInSeconds = device.expiresIn,
                pollIntervalSeconds = device.interval,
                target = target,
            ),
        )
    }

    fun claim(id: UUID, userId: UUID): ClaimedDeviceAuthorizationAttempt? = authorizations
        .claim(ServiceProvider.real_debrid, userId, id, settings.authorizationLease)
        ?.let(::claimedAttempt)

    fun checkpoint(attempt: ClaimedDeviceAuthorizationAttempt, state: DeviceAuthorizationState) {
        if (!authorizations.checkpoint(
                attempt.id,
                attempt.leaseId,
                codec.encrypt(state, approvalContext(attempt.userId, attempt.id)),
            )
        ) {
            throw DeviceAuthorizationConflictException()
        }
    }

    fun release(attempt: ClaimedDeviceAuthorizationAttempt) {
        authorizations.release(attempt.id, attempt.leaseId)
    }

    fun complete(attempt: ClaimedDeviceAuthorizationAttempt, connectionId: UUID) {
        if (!authorizations.complete(attempt.id, attempt.leaseId, connectionId)) {
            throw DeviceAuthorizationConflictException()
        }
    }

    private fun attempt(row: AuthorizationAttempt): DeviceAuthorizationAttempt {
        val accountId = row.accountId
        return if (accountId != null) {
            DeviceAuthorizationAttempt.Completed(
                id = row.id,
                userId = row.userId,
                expiresAt = row.expiresAt,
                interval = row.pollIntervalSeconds,
                connectionId = accountId,
            )
        } else {
            pendingAttempt(row)
        }
    }

    private fun pendingAttempt(row: AuthorizationAttempt) = DeviceAuthorizationAttempt.Pending(
        id = row.id,
        userId = row.userId,
        state = requireNotNull(row.state),
        expiresAt = row.expiresAt,
        interval = row.pollIntervalSeconds,
    )

    private fun claimedAttempt(row: AuthorizationAttempt) = ClaimedDeviceAuthorizationAttempt(
        id = row.id,
        userId = row.userId,
        state = requireNotNull(row.state),
        expiresAt = row.expiresAt,
        interval = row.pollIntervalSeconds,
        leaseId = requireNotNull(row.leaseId),
        target = row.target,
    )
}
