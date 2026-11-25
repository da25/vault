package vault.medialibrary.login

import org.jooq.DSLContext
import org.jooq.Record
import org.jooq.impl.DSL.currentOffsetDateTime
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import vault.medialibrary.credentials.ConnectionCredentials
import vault.medialibrary.credentials.CredentialCodec
import vault.medialibrary.identity.AppUser
import vault.medialibrary.identity.UserRepository
import vault.medialibrary.jooq.tables.references.DEBRID_CONNECTION
import vault.medialibrary.jooq.tables.references.DEBRID_LOGIN
import vault.medialibrary.provider.realdebrid.DeviceCode
import vault.medialibrary.provider.realdebrid.RealDebridUser
import java.time.Instant
import java.util.UUID

class LoginAttempt(
    val id: UUID,
    val state: ByteArray?,
    val expiresAt: Instant,
    val interval: Int,
    val userId: UUID?,
    val leaseId: UUID?,
)

@Repository
class DeviceLoginRepository(
    private val dsl: DSLContext,
    private val users: UserRepository,
    private val codec: CredentialCodec,
    private val settings: DeviceLoginSettings,
) {
    fun accountId(userId: UUID): Long? = dsl.select(DEBRID_CONNECTION.ACCOUNT_ID).from(DEBRID_CONNECTION)
        .where(DEBRID_CONNECTION.USER_ID.eq(userId)).fetchOne(DEBRID_CONNECTION.ACCOUNT_ID)

    fun find(id: UUID): LoginAttempt? = dsl.selectFrom(DEBRID_LOGIN)
        .where(DEBRID_LOGIN.ID.eq(id).and(DEBRID_LOGIN.EXPIRES_AT.gt(currentOffsetDateTime())))
        .fetchOne()?.let(::attempt)

    fun cancel(id: UUID) {
        dsl.deleteFrom(DEBRID_LOGIN).where(DEBRID_LOGIN.ID.eq(id).and(DEBRID_LOGIN.USER_ID.isNull)).execute()
    }

    fun create(device: DeviceCode): LoginAttempt {
        dsl.deleteFrom(DEBRID_LOGIN).where(DEBRID_LOGIN.EXPIRES_AT.le(currentOffsetDateTime())).execute()
        return attempt(
            requireNotNull(
                dsl.fetchOne(
                    """
            INSERT INTO debrid_login (state, expires_at, poll_interval, next_poll_at)
            VALUES (?, CURRENT_TIMESTAMP + (? * INTERVAL '1 second'), ?, CURRENT_TIMESTAMP + (? * INTERVAL '1 second'))
            RETURNING *
        """,
                    codec.encode(AwaitingApproval(device)),
                    device.expiresIn,
                    device.interval,
                    device.interval,
                ),
            ),
        )
    }

    // A database lease prevents concurrent requests or pods from redeeming the same code.
    // No database transaction remains open during a provider request.
    fun claim(id: UUID): LoginAttempt? = dsl.fetchOne(
        """
        UPDATE debrid_login SET lease_id = uuidv7(), lease_until = CURRENT_TIMESTAMP + (? * INTERVAL '1 millisecond'),
            next_poll_at = CURRENT_TIMESTAMP + (poll_interval * INTERVAL '1 second')
        WHERE id = ? AND user_id IS NULL AND expires_at > CURRENT_TIMESTAMP
            AND next_poll_at <= CURRENT_TIMESTAMP AND (lease_until IS NULL OR lease_until <= CURRENT_TIMESTAMP)
        RETURNING *
    """,
        settings.loginLease.toMillis(),
        id,
    )?.let(::attempt)

    fun checkpoint(attempt: LoginAttempt, state: LoginState) {
        val changed = dsl.update(DEBRID_LOGIN).set(DEBRID_LOGIN.STATE, codec.encode(state))
            .where(
                DEBRID_LOGIN.ID.eq(attempt.id).and(DEBRID_LOGIN.LEASE_ID.eq(attempt.leaseId))
                    .and(DEBRID_LOGIN.LEASE_UNTIL.gt(currentOffsetDateTime())),
            )
            .execute()
        if (changed != 1) throw LoginConflict()
    }

    fun release(attempt: LoginAttempt) {
        dsl.execute(
            """
            UPDATE debrid_login SET lease_id = NULL, lease_until = NULL,
                next_poll_at = GREATEST(next_poll_at, CURRENT_TIMESTAMP + (poll_interval * INTERVAL '1 second'))
            WHERE id = ? AND lease_id = ?
        """,
            attempt.id,
            attempt.leaseId,
        )
    }

    @Transactional
    fun complete(attempt: LoginAttempt, user: RealDebridUser, state: Authorized): AppUser {
        val local = users.upsert("https://real-debrid.com", user.id.toString(), user.email, user.username)
        dsl.insertInto(DEBRID_CONNECTION)
            .set(DEBRID_CONNECTION.USER_ID, local.id)
            .set(DEBRID_CONNECTION.ACCOUNT_ID, user.id)
            .set(
                DEBRID_CONNECTION.CREDENTIALS,
                codec.encode(ConnectionCredentials(state.credentials, state.tokens, state.tokensExpireAt)),
            )
            .onConflict(DEBRID_CONNECTION.ACCOUNT_ID).doUpdate()
            .set(DEBRID_CONNECTION.CREDENTIALS, org.jooq.impl.DSL.excluded(DEBRID_CONNECTION.CREDENTIALS))
            .execute()
        val changed = dsl.update(DEBRID_LOGIN)
            .set(DEBRID_LOGIN.USER_ID, local.id)
            .setNull(DEBRID_LOGIN.STATE).setNull(DEBRID_LOGIN.LEASE_ID).setNull(DEBRID_LOGIN.LEASE_UNTIL)
            .where(
                DEBRID_LOGIN.ID.eq(attempt.id).and(DEBRID_LOGIN.LEASE_ID.eq(attempt.leaseId))
                    .and(DEBRID_LOGIN.LEASE_UNTIL.gt(currentOffsetDateTime()))
                    .and(DEBRID_LOGIN.EXPIRES_AT.gt(currentOffsetDateTime())),
            )
            .execute()
        if (changed != 1) throw LoginConflict()
        return local
    }

    private fun attempt(row: Record) = LoginAttempt(
        requireNotNull(row[DEBRID_LOGIN.ID]),
        row[DEBRID_LOGIN.STATE],
        requireNotNull(row[DEBRID_LOGIN.EXPIRES_AT]).toInstant(),
        requireNotNull(row[DEBRID_LOGIN.POLL_INTERVAL]),
        row[DEBRID_LOGIN.USER_ID],
        row[DEBRID_LOGIN.LEASE_ID],
    )
}
