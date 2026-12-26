package vault.medialibrary.realdebrid

import org.springframework.stereotype.Repository
import vault.medialibrary.CredentialCodec
import vault.medialibrary.connection.AccountAuthorizationRepository
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.jooq.tables.records.AccountAuthorizationRecord
import vault.medialibrary.realdebrid.DeviceAuthorizationState.AwaitingApproval
import java.time.Instant
import java.util.UUID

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
)

/** Real-Debrid facade over the shared [AccountAuthorizationRepository]. */
@Repository
class DeviceAuthorizationRepository(
    private val authorizations: AccountAuthorizationRepository,
    private val codec: CredentialCodec,
    private val settings: DeviceAuthorizationSettings,
) {
    fun find(id: UUID, userId: UUID): DeviceAuthorizationAttempt? = authorizations
        .find(ServiceProvider.real_debrid, userId, id)
        ?.let(::attempt)

    fun cancel(id: UUID, userId: UUID) {
        authorizations.cancel(ServiceProvider.real_debrid, userId, id)
    }

    fun create(device: DeviceCode, userId: UUID): DeviceAuthorizationAttempt.Pending = pendingAttempt(
        authorizations.create(
            provider = ServiceProvider.real_debrid,
            userId = userId,
            encryptedState = codec.encode(AwaitingApproval(device)),
            expiresInSeconds = device.expiresIn,
            pollIntervalSeconds = device.interval,
        ),
    )

    fun claim(id: UUID, userId: UUID): ClaimedDeviceAuthorizationAttempt? = authorizations
        .claim(ServiceProvider.real_debrid, userId, id, settings.authorizationLease)
        ?.let(::claimedAttempt)

    fun checkpoint(attempt: ClaimedDeviceAuthorizationAttempt, state: DeviceAuthorizationState) {
        if (!authorizations.checkpoint(attempt.id, attempt.leaseId, codec.encode(state))) {
            throw DeviceAuthorizationConflict()
        }
    }

    fun release(attempt: ClaimedDeviceAuthorizationAttempt) {
        authorizations.release(attempt.id, attempt.leaseId)
    }

    fun complete(attempt: ClaimedDeviceAuthorizationAttempt, connectionId: UUID) {
        if (!authorizations.complete(attempt.id, attempt.leaseId, connectionId)) {
            throw DeviceAuthorizationConflict()
        }
    }

    private fun attempt(row: AccountAuthorizationRecord): DeviceAuthorizationAttempt {
        val accountId = row.accountId
        return if (accountId != null) {
            DeviceAuthorizationAttempt.Completed(
                id = requireNotNull(row.id),
                userId = requireNotNull(row.userId),
                expiresAt = requireNotNull(row.expiresAt).toInstant(),
                interval = requireNotNull(row.pollIntervalSeconds),
                connectionId = accountId,
            )
        } else {
            pendingAttempt(row)
        }
    }

    private fun pendingAttempt(row: AccountAuthorizationRecord) = DeviceAuthorizationAttempt.Pending(
        id = requireNotNull(row.id),
        userId = requireNotNull(row.userId),
        state = requireNotNull(row.state),
        expiresAt = requireNotNull(row.expiresAt).toInstant(),
        interval = requireNotNull(row.pollIntervalSeconds),
    )

    private fun claimedAttempt(row: AccountAuthorizationRecord) = ClaimedDeviceAuthorizationAttempt(
        id = requireNotNull(row.id),
        userId = requireNotNull(row.userId),
        state = requireNotNull(row.state),
        expiresAt = requireNotNull(row.expiresAt).toInstant(),
        interval = requireNotNull(row.pollIntervalSeconds),
        leaseId = requireNotNull(row.leaseId),
    )
}
