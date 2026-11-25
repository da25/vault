package vault.medialibrary.connection

import org.jooq.DSLContext
import org.jooq.impl.DSL.currentOffsetDateTime
import org.springframework.stereotype.Repository
import vault.medialibrary.jooq.tables.records.DebridConnectionRecord
import vault.medialibrary.jooq.tables.references.DEBRID_CONNECTION
import java.util.UUID

data class ConnectionSummary(val id: UUID, val accountId: Long) {
    val provider: String = "real_debrid"
}

@Repository
class ConnectionRepository(private val dsl: DSLContext, private val settings: ConnectionSettings) {
    fun findByUserId(userId: UUID): List<ConnectionSummary> =
        dsl.select(DEBRID_CONNECTION.ID, DEBRID_CONNECTION.ACCOUNT_ID)
            .from(DEBRID_CONNECTION)
            .where(DEBRID_CONNECTION.USER_ID.eq(userId))
            .orderBy(DEBRID_CONNECTION.ID)
            .fetch { row ->
                ConnectionSummary(
                    id = requireNotNull(row[DEBRID_CONNECTION.ID]),
                    accountId = requireNotNull(row[DEBRID_CONNECTION.ACCOUNT_ID]),
                )
            }

    fun findOwned(userId: UUID, id: UUID): DebridConnectionRecord? = dsl.selectFrom(DEBRID_CONNECTION)
        .where(DEBRID_CONNECTION.ID.eq(id).and(DEBRID_CONNECTION.USER_ID.eq(userId))).fetchOne()

    // The ciphertext comparison also fences a concurrent reauthorization of this connection.
    fun claimRefresh(connection: DebridConnectionRecord): DebridConnectionRecord? = dsl.fetchOne(
        """
        UPDATE debrid_connection SET refresh_lease_id = uuidv7(),
            refresh_lease_until = CURRENT_TIMESTAMP + (? * INTERVAL '1 millisecond')
        WHERE id = ? AND user_id = ? AND credentials = ?
            AND (refresh_lease_until IS NULL OR refresh_lease_until <= CURRENT_TIMESTAMP)
        RETURNING *
    """,
        settings.refreshLease.toMillis(),
        connection.id,
        connection.userId,
        connection.credentials,
    )
        ?.into(DEBRID_CONNECTION)

    fun saveRefreshed(connection: DebridConnectionRecord, credentials: ByteArray) {
        val changed = dsl.update(DEBRID_CONNECTION).set(DEBRID_CONNECTION.CREDENTIALS, credentials)
            .setNull(DEBRID_CONNECTION.REFRESH_LEASE_ID).setNull(DEBRID_CONNECTION.REFRESH_LEASE_UNTIL)
            .where(
                DEBRID_CONNECTION.ID.eq(connection.id)
                    .and(DEBRID_CONNECTION.REFRESH_LEASE_ID.eq(connection.refreshLeaseId))
                    .and(DEBRID_CONNECTION.REFRESH_LEASE_UNTIL.gt(currentOffsetDateTime()))
                    .and(DEBRID_CONNECTION.CREDENTIALS.eq(connection.credentials)),
            )
            .execute()
        if (changed != 1) throw ConnectionBusy()
    }

    fun releaseRefresh(connection: DebridConnectionRecord) {
        dsl.update(DEBRID_CONNECTION)
            .setNull(DEBRID_CONNECTION.REFRESH_LEASE_ID).setNull(DEBRID_CONNECTION.REFRESH_LEASE_UNTIL)
            .where(
                DEBRID_CONNECTION.ID.eq(connection.id)
                    .and(DEBRID_CONNECTION.REFRESH_LEASE_ID.eq(connection.refreshLeaseId)),
            )
            .execute()
    }
}
