package vault.medialibrary.authorization

import org.jooq.DSLContext
import org.jooq.Record
import org.jooq.impl.DSL.currentOffsetDateTime
import org.springframework.stereotype.Repository
import vault.medialibrary.authorization.DeviceAuthorizationState.AwaitingApproval
import vault.medialibrary.connection.ExpiredAuthorizationCleaner
import vault.medialibrary.credentials.CredentialCodec
import vault.medialibrary.jooq.tables.references.REAL_DEBRID_DEVICE_AUTHORIZATION
import vault.medialibrary.provider.realdebrid.DeviceCode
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

/** Persistence for pending Real-Debrid device authorizations. Owns only its own table. */
@Repository
class DeviceAuthorizationRepository(
    private val dsl: DSLContext,
    private val codec: CredentialCodec,
    private val settings: DeviceAuthorizationSettings,
) : ExpiredAuthorizationCleaner {
    fun find(id: UUID, userId: UUID): DeviceAuthorizationAttempt? = dsl
        .selectFrom(REAL_DEBRID_DEVICE_AUTHORIZATION)
        .where(
            REAL_DEBRID_DEVICE_AUTHORIZATION.ID
                .eq(id)
                .and(REAL_DEBRID_DEVICE_AUTHORIZATION.USER_ID.eq(userId))
                .and(REAL_DEBRID_DEVICE_AUTHORIZATION.EXPIRES_AT.gt(currentOffsetDateTime())),
        ).fetchOne()
        ?.let(::attempt)

    fun cancel(id: UUID, userId: UUID) {
        dsl
            .deleteFrom(REAL_DEBRID_DEVICE_AUTHORIZATION)
            .where(
                REAL_DEBRID_DEVICE_AUTHORIZATION.ID
                    .eq(id)
                    .and(REAL_DEBRID_DEVICE_AUTHORIZATION.USER_ID.eq(userId))
                    .and(REAL_DEBRID_DEVICE_AUTHORIZATION.CONNECTION_ID.isNull),
            ).execute()
    }

    override fun deleteExpired(): Int = dsl
        .deleteFrom(REAL_DEBRID_DEVICE_AUTHORIZATION)
        .where(REAL_DEBRID_DEVICE_AUTHORIZATION.EXPIRES_AT.le(currentOffsetDateTime()))
        .execute()

    fun create(device: DeviceCode, userId: UUID): DeviceAuthorizationAttempt.Pending = pendingAttempt(
        requireNotNull(
            dsl.fetchOne(
                """
            INSERT INTO real_debrid_device_authorization (user_id, state, expires_at, poll_interval, next_poll_at)
            VALUES (?, ?, CURRENT_TIMESTAMP + (? * INTERVAL '1 second'), ?,
                CURRENT_TIMESTAMP + (? * INTERVAL '1 second'))
            RETURNING *
        """,
                userId,
                codec.encode(AwaitingApproval(device)),
                device.expiresIn,
                device.interval,
                device.interval,
            ),
        ),
    )

    // Admit one poll while its lease is valid; checkpoint/completion fence stale database writes.
    // A lease cannot make remote redemption exactly once if it expires or the process crashes.
    // No database transaction remains open during a provider request.
    fun claim(id: UUID, userId: UUID): ClaimedDeviceAuthorizationAttempt? = dsl
        .fetchOne(
            """
        UPDATE real_debrid_device_authorization SET lease_id = uuidv7(), lease_until = CURRENT_TIMESTAMP + (? * INTERVAL '1 millisecond'),
            next_poll_at = CURRENT_TIMESTAMP + (poll_interval * INTERVAL '1 second')
        WHERE id = ? AND user_id = ? AND connection_id IS NULL AND expires_at > CURRENT_TIMESTAMP
            AND next_poll_at <= CURRENT_TIMESTAMP AND (lease_until IS NULL OR lease_until <= CURRENT_TIMESTAMP)
        RETURNING *
    """,
            settings.authorizationLease.toMillis(),
            id,
            userId,
        )?.let(::claimedAttempt)

    fun checkpoint(attempt: ClaimedDeviceAuthorizationAttempt, state: DeviceAuthorizationState) {
        val changed =
            dsl
                .update(REAL_DEBRID_DEVICE_AUTHORIZATION)
                .set(REAL_DEBRID_DEVICE_AUTHORIZATION.STATE, codec.encode(state))
                .where(
                    REAL_DEBRID_DEVICE_AUTHORIZATION.ID
                        .eq(attempt.id)
                        .and(REAL_DEBRID_DEVICE_AUTHORIZATION.LEASE_ID.eq(attempt.leaseId))
                        .and(REAL_DEBRID_DEVICE_AUTHORIZATION.LEASE_UNTIL.gt(currentOffsetDateTime())),
                ).execute()
        if (changed != 1) {
            throw DeviceAuthorizationConflict()
        }
    }

    fun release(attempt: ClaimedDeviceAuthorizationAttempt) {
        dsl.execute(
            """
            UPDATE real_debrid_device_authorization SET lease_id = NULL, lease_until = NULL,
                next_poll_at = GREATEST(next_poll_at, CURRENT_TIMESTAMP + (poll_interval * INTERVAL '1 second'))
            WHERE id = ? AND lease_id = ?
        """,
            attempt.id,
            attempt.leaseId,
        )
    }

    /** Records the idempotent completion receipt and discards secret state; fenced by the active lease. */
    fun complete(attempt: ClaimedDeviceAuthorizationAttempt, connectionId: UUID) {
        val changed =
            dsl
                .update(REAL_DEBRID_DEVICE_AUTHORIZATION)
                .set(REAL_DEBRID_DEVICE_AUTHORIZATION.CONNECTION_ID, connectionId)
                .setNull(REAL_DEBRID_DEVICE_AUTHORIZATION.STATE)
                .setNull(REAL_DEBRID_DEVICE_AUTHORIZATION.LEASE_ID)
                .setNull(REAL_DEBRID_DEVICE_AUTHORIZATION.LEASE_UNTIL)
                .where(
                    REAL_DEBRID_DEVICE_AUTHORIZATION.ID
                        .eq(attempt.id)
                        .and(REAL_DEBRID_DEVICE_AUTHORIZATION.LEASE_ID.eq(attempt.leaseId))
                        .and(REAL_DEBRID_DEVICE_AUTHORIZATION.LEASE_UNTIL.gt(currentOffsetDateTime()))
                        .and(REAL_DEBRID_DEVICE_AUTHORIZATION.EXPIRES_AT.gt(currentOffsetDateTime())),
                ).execute()
        if (changed != 1) {
            throw DeviceAuthorizationConflict()
        }
    }

    private fun attempt(row: Record): DeviceAuthorizationAttempt {
        val connectionId = row[REAL_DEBRID_DEVICE_AUTHORIZATION.CONNECTION_ID]
        return if (connectionId != null) {
            DeviceAuthorizationAttempt.Completed(
                id = requireNotNull(row[REAL_DEBRID_DEVICE_AUTHORIZATION.ID]),
                userId = requireNotNull(row[REAL_DEBRID_DEVICE_AUTHORIZATION.USER_ID]),
                expiresAt = requireNotNull(row[REAL_DEBRID_DEVICE_AUTHORIZATION.EXPIRES_AT]).toInstant(),
                interval = requireNotNull(row[REAL_DEBRID_DEVICE_AUTHORIZATION.POLL_INTERVAL]),
                connectionId = connectionId,
            )
        } else {
            pendingAttempt(row)
        }
    }

    private fun pendingAttempt(row: Record) = DeviceAuthorizationAttempt.Pending(
        id = requireNotNull(row[REAL_DEBRID_DEVICE_AUTHORIZATION.ID]),
        userId = requireNotNull(row[REAL_DEBRID_DEVICE_AUTHORIZATION.USER_ID]),
        state = requireNotNull(row[REAL_DEBRID_DEVICE_AUTHORIZATION.STATE]),
        expiresAt = requireNotNull(row[REAL_DEBRID_DEVICE_AUTHORIZATION.EXPIRES_AT]).toInstant(),
        interval = requireNotNull(row[REAL_DEBRID_DEVICE_AUTHORIZATION.POLL_INTERVAL]),
    )

    private fun claimedAttempt(row: Record) = ClaimedDeviceAuthorizationAttempt(
        id = requireNotNull(row[REAL_DEBRID_DEVICE_AUTHORIZATION.ID]),
        userId = requireNotNull(row[REAL_DEBRID_DEVICE_AUTHORIZATION.USER_ID]),
        state = requireNotNull(row[REAL_DEBRID_DEVICE_AUTHORIZATION.STATE]),
        expiresAt = requireNotNull(row[REAL_DEBRID_DEVICE_AUTHORIZATION.EXPIRES_AT]).toInstant(),
        interval = requireNotNull(row[REAL_DEBRID_DEVICE_AUTHORIZATION.POLL_INTERVAL]),
        leaseId = requireNotNull(row[REAL_DEBRID_DEVICE_AUTHORIZATION.LEASE_ID]),
    )
}
