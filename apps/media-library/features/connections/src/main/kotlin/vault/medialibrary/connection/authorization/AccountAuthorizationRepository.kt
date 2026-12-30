package vault.medialibrary.connection.authorization

import org.jooq.DSLContext
import org.springframework.stereotype.Repository
import vault.medialibrary.connection.AuthorizedAccount
import vault.medialibrary.connection.ConnectionBusyException
import vault.medialibrary.connection.LinkedAccountId
import vault.medialibrary.connection.OwnerId
import vault.medialibrary.connection.ReconnectMismatchException
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.jooq.tables.records.AccountAuthorizationRecord
import vault.medialibrary.jooq.tables.references.ACCOUNT_AUTHORIZATION
import vault.medialibrary.persistence.databaseTimestamp
import java.time.Duration
import java.time.Instant
import java.util.UUID

class AuthorizationAttempt(
    val id: UUID,
    val userId: UUID,
    val state: ByteArray?,
    val expiresAt: Instant,
    val pollIntervalSeconds: Int,
    val leaseId: UUID?,
    val accountId: UUID?,
    val target: AuthorizedAccount? = null,
)

private fun AccountAuthorizationRecord.snapshot(): AuthorizationAttempt {
    val owner = requireNotNull(userId)
    return AuthorizationAttempt(
        id = requireNotNull(id),
        userId = owner,
        state = state,
        expiresAt = requireNotNull(expiresAt).toInstant(),
        pollIntervalSeconds = requireNotNull(pollIntervalSeconds),
        leaseId = leaseId,
        accountId = accountId,
        target = targetId?.let {
            AuthorizedAccount(
                OwnerId(owner),
                LinkedAccountId(it),
                requireNotNull(targetGeneration),
            )
        },
    )
}

/**
 * Shared persistence for ephemeral per-user device-code authorization attempts across all providers.
 */
@Repository
class AccountAuthorizationRepository(private val dsl: DSLContext) {
    fun find(provider: ServiceProvider, userId: UUID, id: UUID): AuthorizationAttempt? = dsl
        .selectFrom(ACCOUNT_AUTHORIZATION)
        .where(
            ACCOUNT_AUTHORIZATION.ID
                .eq(id)
                .and(ACCOUNT_AUTHORIZATION.USER_ID.eq(userId))
                .and(ACCOUNT_AUTHORIZATION.PROVIDER.eq(provider))
                .and(ACCOUNT_AUTHORIZATION.EXPIRES_AT.gt(databaseTimestamp())),
        ).fetchOne()
        ?.snapshot()

    fun create(
        provider: ServiceProvider,
        userId: UUID,
        encryptedState: ByteArray,
        attemptId: UUID,
        expiresInSeconds: Long,
        pollIntervalSeconds: Int,
        target: AuthorizedAccount? = null,
    ): AuthorizationAttempt {
        require(target == null || target.owner.value == userId)
        // A grant can change while the provider issues its device code. Persist only the original grant.
        return dsl
            .fetchOne(
                """
            INSERT INTO account_authorization (
                id, user_id, provider, state, expires_at, poll_interval_seconds, next_poll_at, target_id, target_generation
            )
            SELECT ?, ?, ?::service_provider, ?, statement_timestamp() + (? * INTERVAL '1 second'), ?,
                statement_timestamp() + (? * INTERVAL '1 second'), ?, ?
            WHERE ?::uuid IS NULL OR EXISTS (
                SELECT 1 FROM linked_account
                WHERE id = ? AND user_id = ? AND provider = ?::service_provider AND authorization_generation = ?
            )
            RETURNING *
            """,
                attemptId,
                userId,
                provider.literal,
                encryptedState,
                expiresInSeconds,
                pollIntervalSeconds,
                pollIntervalSeconds,
                target?.account?.value,
                target?.authorizationGeneration,
                target?.account?.value,
                target?.account?.value,
                userId,
                provider.literal,
                target?.authorizationGeneration,
            )?.into(ACCOUNT_AUTHORIZATION)
            ?.snapshot() ?: throw ReconnectMismatchException()
    }

    fun providerFor(userId: UUID, id: UUID): ServiceProvider? = dsl
        .select(ACCOUNT_AUTHORIZATION.PROVIDER)
        .from(ACCOUNT_AUTHORIZATION)
        .where(ACCOUNT_AUTHORIZATION.USER_ID.eq(userId))
        .and(ACCOUNT_AUTHORIZATION.ID.eq(id))
        .and(ACCOUNT_AUTHORIZATION.EXPIRES_AT.gt(databaseTimestamp()))
        .fetchOne(ACCOUNT_AUTHORIZATION.PROVIDER)

    fun claim(provider: ServiceProvider, userId: UUID, id: UUID, leaseDuration: Duration): AuthorizationAttempt? = dsl
        .fetchOne(
            """
        UPDATE account_authorization
        SET lease_id = uuidv7(),
            lease_until = statement_timestamp() + (? * INTERVAL '1 millisecond'),
            next_poll_at = statement_timestamp() + (poll_interval_seconds * INTERVAL '1 second')
        WHERE id = ?
          AND user_id = ?
          AND provider = ?::service_provider
          AND account_id IS NULL
          AND expires_at > statement_timestamp()
          AND next_poll_at <= statement_timestamp()
          AND (lease_until IS NULL OR lease_until <= statement_timestamp())
        RETURNING *
    """,
            leaseDuration.toMillis(),
            id,
            userId,
            provider.literal,
        )?.into(ACCOUNT_AUTHORIZATION)
        ?.snapshot()

    fun checkpoint(id: UUID, leaseId: UUID, encryptedState: ByteArray): Boolean {
        val changed =
            dsl
                .update(ACCOUNT_AUTHORIZATION)
                .set(ACCOUNT_AUTHORIZATION.STATE, encryptedState)
                .where(
                    ACCOUNT_AUTHORIZATION.ID
                        .eq(id)
                        .and(ACCOUNT_AUTHORIZATION.LEASE_ID.eq(leaseId))
                        .and(ACCOUNT_AUTHORIZATION.LEASE_UNTIL.gt(databaseTimestamp()))
                        .and(ACCOUNT_AUTHORIZATION.EXPIRES_AT.gt(databaseTimestamp())),
                ).execute()
        return changed == 1
    }

    fun updateNextPoll(id: UUID, leaseId: UUID, pollIntervalSeconds: Int) {
        val changed = dsl.execute(
            """
            UPDATE account_authorization
            SET poll_interval_seconds = ?,
                next_poll_at = statement_timestamp() + (? * INTERVAL '1 second'),
                lease_id = NULL,
                lease_until = NULL
            WHERE id = ? AND lease_id = ? AND lease_until > clock_timestamp() AND expires_at > clock_timestamp()
        """,
            pollIntervalSeconds,
            pollIntervalSeconds,
            id,
            leaseId,
        )
        if (changed != 1) {
            throw ConnectionBusyException()
        }
    }

    fun release(id: UUID, leaseId: UUID) {
        dsl.execute(
            """
            UPDATE account_authorization
            SET lease_id = NULL,
                lease_until = NULL,
                next_poll_at = GREATEST(next_poll_at, statement_timestamp() + (poll_interval_seconds * INTERVAL '1 second'))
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
                        .and(ACCOUNT_AUTHORIZATION.LEASE_UNTIL.gt(databaseTimestamp()))
                        .and(ACCOUNT_AUTHORIZATION.EXPIRES_AT.gt(databaseTimestamp())),
                ).execute()
        return changed == 1
    }

    fun terminatePoll(id: UUID, leaseId: UUID): Boolean = dsl
        .deleteFrom(ACCOUNT_AUTHORIZATION)
        .where(ACCOUNT_AUTHORIZATION.ID.eq(id))
        .and(ACCOUNT_AUTHORIZATION.ACCOUNT_ID.isNull)
        .and(ACCOUNT_AUTHORIZATION.LEASE_ID.eq(leaseId))
        .and(ACCOUNT_AUTHORIZATION.LEASE_UNTIL.gt(databaseTimestamp()))
        .execute() == 1

    fun cancel(provider: ServiceProvider, userId: UUID, id: UUID): Boolean = dsl
        .deleteFrom(ACCOUNT_AUTHORIZATION)
        .where(
            ACCOUNT_AUTHORIZATION.ID
                .eq(id)
                .and(ACCOUNT_AUTHORIZATION.USER_ID.eq(userId))
                .and(ACCOUNT_AUTHORIZATION.PROVIDER.eq(provider))
                .and(ACCOUNT_AUTHORIZATION.ACCOUNT_ID.isNull),
        ).execute() > 0

    fun deleteExpired(): Int = dsl
        .deleteFrom(ACCOUNT_AUTHORIZATION)
        .where(ACCOUNT_AUTHORIZATION.EXPIRES_AT.le(databaseTimestamp()))
        .execute()
}
