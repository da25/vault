package vault.medialibrary.realdebrid

import org.jooq.DSLContext
import org.jooq.Record
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException
import vault.medialibrary.identity.AppUser
import vault.medialibrary.identity.UserRepository
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID

class LoginAttempt(
    val id: UUID,
    val state: ByteArray?,
    val expiresAt: Instant,
    val interval: Int,
    val userId: UUID?,
    val leaseId: UUID?
)

class ConnectionCredentials(val client: DeviceCredentials, val tokens: Tokens, val expiresAt: Instant)

@Repository
class DeviceLoginRepository(private val dsl: DSLContext, private val users: UserRepository, private val codec: LoginStateCodec) {
    fun accountId(userId: UUID): Long = requireNotNull(dsl.fetchOne(
        "SELECT account_id FROM debrid_connection WHERE user_id = ?", userId
    )?.get("account_id", Long::class.java))

    fun find(id: UUID): LoginAttempt? = dsl.fetchOne(
        "SELECT * FROM debrid_login WHERE id = ? AND expires_at > CURRENT_TIMESTAMP", id
    )?.let(::attempt)

    fun cancel(id: UUID) {
        dsl.execute("DELETE FROM debrid_login WHERE id = ? AND user_id IS NULL", id)
    }

    fun create(device: DeviceCode): LoginAttempt {
        dsl.execute("DELETE FROM debrid_login WHERE expires_at <= CURRENT_TIMESTAMP")
        return attempt(requireNotNull(dsl.fetchOne("""
            INSERT INTO debrid_login (state, expires_at, poll_interval, next_poll_at)
            VALUES (?, CURRENT_TIMESTAMP + (? * INTERVAL '1 second'), ?, CURRENT_TIMESTAMP + (? * INTERVAL '1 second'))
            RETURNING *
        """, codec.encode(LoginState(device)), device.expiresIn, device.interval, device.interval)))
    }

    // A database lease prevents concurrent requests or pods from redeeming the same code.
    // No database transaction remains open during a provider request.
    fun claim(id: UUID): LoginAttempt? = dsl.fetchOne("""
        UPDATE debrid_login SET lease_id = uuidv7(), lease_until = CURRENT_TIMESTAMP + INTERVAL '60 seconds',
            next_poll_at = CURRENT_TIMESTAMP + (poll_interval * INTERVAL '1 second')
        WHERE id = ? AND user_id IS NULL AND expires_at > CURRENT_TIMESTAMP
            AND next_poll_at <= CURRENT_TIMESTAMP AND (lease_until IS NULL OR lease_until <= CURRENT_TIMESTAMP)
        RETURNING *
    """, id)?.let(::attempt)

    fun checkpoint(attempt: LoginAttempt, state: LoginState) {
        val changed = dsl.execute("UPDATE debrid_login SET state = ? WHERE id = ? AND lease_id = ? AND lease_until > CURRENT_TIMESTAMP",
            codec.encode(state), attempt.id, attempt.leaseId)
        if (changed != 1) throw ResponseStatusException(HttpStatus.CONFLICT, "Login attempt changed; retry")
    }

    fun release(attempt: LoginAttempt) {
        dsl.execute("""
            UPDATE debrid_login SET lease_id = NULL, lease_until = NULL,
                next_poll_at = GREATEST(next_poll_at, CURRENT_TIMESTAMP + (poll_interval * INTERVAL '1 second'))
            WHERE id = ? AND lease_id = ?
        """, attempt.id, attempt.leaseId)
    }

    @Transactional
    fun complete(attempt: LoginAttempt, user: RealDebridUser, state: LoginState): AppUser {
        val local = users.upsert("https://real-debrid.com", user.id.toString(), user.email, user.username)
        dsl.execute("""
            INSERT INTO debrid_connection (user_id, account_id, credentials) VALUES (?, ?, ?)
            ON CONFLICT (account_id) DO UPDATE SET credentials = EXCLUDED.credentials
        """, local.id, user.id, codec.encode(ConnectionCredentials(
            requireNotNull(state.credentials), requireNotNull(state.tokens), requireNotNull(state.tokensExpireAt))))
        val changed = dsl.execute("""
            UPDATE debrid_login SET user_id = ?, state = NULL, lease_id = NULL, lease_until = NULL
            WHERE id = ? AND lease_id = ? AND lease_until > CURRENT_TIMESTAMP AND expires_at > CURRENT_TIMESTAMP
        """, local.id, attempt.id, attempt.leaseId)
        if (changed != 1) throw ResponseStatusException(HttpStatus.CONFLICT, "Login attempt changed; retry")
        return local
    }

    private fun attempt(row: Record) = LoginAttempt(
        requireNotNull(row.get("id", UUID::class.java)), row.get("state", ByteArray::class.java),
        requireNotNull(row.get("expires_at", OffsetDateTime::class.java)).toInstant(),
        requireNotNull(row.get("poll_interval", Int::class.java)), row.get("user_id", UUID::class.java),
        row.get("lease_id", UUID::class.java)
    )
}
