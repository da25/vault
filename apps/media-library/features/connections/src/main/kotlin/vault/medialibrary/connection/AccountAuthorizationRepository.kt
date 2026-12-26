package vault.medialibrary.connection

import org.jooq.DSLContext
import org.jooq.impl.DSL.currentOffsetDateTime
import org.springframework.stereotype.Repository
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.jooq.tables.records.AccountAuthorizationRecord
import vault.medialibrary.jooq.tables.references.ACCOUNT_AUTHORIZATION
import java.time.Duration
import java.util.UUID

/**
 * Shared persistence for ephemeral per-user device-code authorization attempts across all providers.
 * Owns `account_authorization` and purges expired rows via [ExpiredAuthorizationCleaner].
 */
@Repository
class AccountAuthorizationRepository(private val dsl: DSLContext) : ExpiredAuthorizationCleaner {
    fun find(provider: ServiceProvider, userId: UUID, id: UUID): AccountAuthorizationRecord? = dsl
        .selectFrom(ACCOUNT_AUTHORIZATION)
        .where(
            ACCOUNT_AUTHORIZATION.ID
                .eq(id)
                .and(ACCOUNT_AUTHORIZATION.USER_ID.eq(userId))
                .and(ACCOUNT_AUTHORIZATION.PROVIDER.eq(provider))
                .and(ACCOUNT_AUTHORIZATION.EXPIRES_AT.gt(currentOffsetDateTime())),
        ).fetchOne()

    fun create(
        provider: ServiceProvider,
        userId: UUID,
        encryptedState: ByteArray,
        expiresInSeconds: Long,
        pollIntervalSeconds: Int,
    ): AccountAuthorizationRecord = requireNotNull(
        dsl
            .fetchOne(
                """
            INSERT INTO account_authorization (user_id, provider, state, expires_at, poll_interval_seconds, next_poll_at)
            VALUES (?, ?::service_provider, ?, CURRENT_TIMESTAMP + (? * INTERVAL '1 second'), ?,
                CURRENT_TIMESTAMP + (? * INTERVAL '1 second'))
            RETURNING *
        """,
                userId,
                provider.literal,
                encryptedState,
                expiresInSeconds,
                pollIntervalSeconds,
                pollIntervalSeconds,
            )?.into(ACCOUNT_AUTHORIZATION),
    )

    fun claim(
        provider: ServiceProvider,
        userId: UUID,
        id: UUID,
        leaseDuration: Duration,
    ): AccountAuthorizationRecord? = dsl
        .fetchOne(
            """
        UPDATE account_authorization
        SET lease_id = uuidv7(),
            lease_until = CURRENT_TIMESTAMP + (? * INTERVAL '1 millisecond'),
            next_poll_at = CURRENT_TIMESTAMP + (poll_interval_seconds * INTERVAL '1 second')
        WHERE id = ?
          AND user_id = ?
          AND provider = ?::service_provider
          AND account_id IS NULL
          AND expires_at > CURRENT_TIMESTAMP
          AND next_poll_at <= CURRENT_TIMESTAMP
          AND (lease_until IS NULL OR lease_until <= CURRENT_TIMESTAMP)
        RETURNING *
    """,
            leaseDuration.toMillis(),
            id,
            userId,
            provider.literal,
        )?.into(ACCOUNT_AUTHORIZATION)

    fun checkpoint(id: UUID, leaseId: UUID, encryptedState: ByteArray): Boolean {
        val changed =
            dsl
                .update(ACCOUNT_AUTHORIZATION)
                .set(ACCOUNT_AUTHORIZATION.STATE, encryptedState)
                .where(
                    ACCOUNT_AUTHORIZATION.ID
                        .eq(id)
                        .and(ACCOUNT_AUTHORIZATION.LEASE_ID.eq(leaseId))
                        .and(ACCOUNT_AUTHORIZATION.LEASE_UNTIL.gt(currentOffsetDateTime())),
                ).execute()
        return changed == 1
    }

    fun updateNextPoll(id: UUID, leaseId: UUID, pollIntervalSeconds: Int) {
        dsl.execute(
            """
            UPDATE account_authorization
            SET poll_interval_seconds = ?,
                next_poll_at = CURRENT_TIMESTAMP + (? * INTERVAL '1 second'),
                lease_id = NULL,
                lease_until = NULL
            WHERE id = ? AND lease_id = ?
        """,
            pollIntervalSeconds,
            pollIntervalSeconds,
            id,
            leaseId,
        )
    }

    fun release(id: UUID, leaseId: UUID) {
        dsl.execute(
            """
            UPDATE account_authorization
            SET lease_id = NULL,
                lease_until = NULL,
                next_poll_at = GREATEST(next_poll_at, CURRENT_TIMESTAMP + (poll_interval_seconds * INTERVAL '1 second'))
            WHERE id = ? AND lease_id = ?
        """,
            id,
            leaseId,
        )
    }

    /** Records the idempotent completion receipt and wipes secret state atomically; fenced by the active lease. */
    fun complete(id: UUID, leaseId: UUID, accountId: UUID): Boolean {
        val changed =
            dsl
                .update(ACCOUNT_AUTHORIZATION)
                .set(ACCOUNT_AUTHORIZATION.ACCOUNT_ID, accountId)
                .setNull(ACCOUNT_AUTHORIZATION.STATE)
                .setNull(ACCOUNT_AUTHORIZATION.LEASE_ID)
                .setNull(ACCOUNT_AUTHORIZATION.LEASE_UNTIL)
                .where(
                    ACCOUNT_AUTHORIZATION.ID
                        .eq(id)
                        .and(ACCOUNT_AUTHORIZATION.LEASE_ID.eq(leaseId))
                        .and(ACCOUNT_AUTHORIZATION.LEASE_UNTIL.gt(currentOffsetDateTime()))
                        .and(ACCOUNT_AUTHORIZATION.EXPIRES_AT.gt(currentOffsetDateTime())),
                ).execute()
        return changed == 1
    }

    fun cancel(provider: ServiceProvider, userId: UUID, id: UUID): Boolean = dsl
        .deleteFrom(ACCOUNT_AUTHORIZATION)
        .where(
            ACCOUNT_AUTHORIZATION.ID
                .eq(id)
                .and(ACCOUNT_AUTHORIZATION.USER_ID.eq(userId))
                .and(ACCOUNT_AUTHORIZATION.PROVIDER.eq(provider))
                .and(ACCOUNT_AUTHORIZATION.ACCOUNT_ID.isNull),
        ).execute() > 0

    override fun deleteExpired(): Int = dsl
        .deleteFrom(ACCOUNT_AUTHORIZATION)
        .where(ACCOUNT_AUTHORIZATION.EXPIRES_AT.le(currentOffsetDateTime()))
        .execute()
}
