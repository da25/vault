package vault.medialibrary.connection

import org.jooq.DSLContext
import org.jooq.impl.DSL.currentOffsetDateTime
import org.jooq.impl.DSL.field
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.jooq.tables.records.ServiceConnectionRecord
import vault.medialibrary.jooq.tables.references.DEBRID_CONNECTION
import vault.medialibrary.jooq.tables.references.SERVICE_CONNECTION
import java.util.UUID

data class ConnectionSummary(
    val id: UUID,
    val externalAccountId: String?,
    val provider: ServiceProvider,
)

@Repository
class ConnectionRepository(
    private val dsl: DSLContext,
    private val settings: ConnectionSettings,
) {
    fun findByUserId(userId: UUID): List<ConnectionSummary> = dsl
        .select(SERVICE_CONNECTION.ID, SERVICE_CONNECTION.EXTERNAL_ACCOUNT_ID, SERVICE_CONNECTION.PROVIDER)
        .from(SERVICE_CONNECTION)
        .where(SERVICE_CONNECTION.USER_ID.eq(userId))
        .orderBy(SERVICE_CONNECTION.ID)
        .fetch { row ->
            ConnectionSummary(
                id = requireNotNull(row[SERVICE_CONNECTION.ID]),
                externalAccountId = row[SERVICE_CONNECTION.EXTERNAL_ACCOUNT_ID],
                provider = requireNotNull(row[SERVICE_CONNECTION.PROVIDER]),
            )
        }

    fun findOwned(userId: UUID, id: UUID): ServiceConnectionRecord? = dsl
        .selectFrom(SERVICE_CONNECTION)
        .where(
            SERVICE_CONNECTION.ID
                .eq(id)
                .and(SERVICE_CONNECTION.USER_ID.eq(userId)),
        ).fetchOne()

    fun summary(userId: UUID, id: UUID): ConnectionSummary {
        val row = findOwned(userId, id) ?: throw ConnectionNotFound()
        return ConnectionSummary(id = row.id!!, externalAccountId = row.externalAccountId, provider = row.provider!!)
    }

    fun deleteOwned(userId: UUID, id: UUID) {
        val deleted =
            dsl
                .deleteFrom(SERVICE_CONNECTION)
                .where(
                    SERVICE_CONNECTION.ID
                        .eq(id)
                        .and(SERVICE_CONNECTION.USER_ID.eq(userId)),
                ).execute()
        if (deleted != 1) {
            throw ConnectionNotFound()
        }
    }

    @Transactional
    fun connectDebrid(
        provider: ServiceProvider,
        userId: UUID,
        externalAccountId: String,
        credentials: ByteArray,
    ): UUID {
        // Connections are per app user: several users may link one account, and one user may link several.
        // Relinking an account this user already owns replaces its credentials.
        val id =
            requireNotNull(
                dsl
                    .insertInto(SERVICE_CONNECTION)
                    .set(SERVICE_CONNECTION.USER_ID, userId)
                    .set(SERVICE_CONNECTION.PROVIDER, provider)
                    .set(SERVICE_CONNECTION.EXTERNAL_ACCOUNT_ID, externalAccountId)
                    .set(SERVICE_CONNECTION.CREDENTIALS, credentials)
                    .onConflict(
                        SERVICE_CONNECTION.USER_ID,
                        SERVICE_CONNECTION.PROVIDER,
                        SERVICE_CONNECTION.EXTERNAL_ACCOUNT_ID,
                    ).doUpdate()
                    .set(SERVICE_CONNECTION.CREDENTIALS, credentials)
                    // Reauthorization invalidates in-flight work; ordinary token refresh does not change this value.
                    .set(SERVICE_CONNECTION.AUTHORIZATION_GENERATION, field("uuidv7()", UUID::class.java))
                    .setNull(SERVICE_CONNECTION.REFRESH_LEASE_ID)
                    .setNull(SERVICE_CONNECTION.REFRESH_LEASE_UNTIL)
                    .returningResult(SERVICE_CONNECTION.ID)
                    .fetchSingle(SERVICE_CONNECTION.ID),
            )
        // Always lock the service parent before its debrid extension, including reauthorization.
        dsl
            .insertInto(DEBRID_CONNECTION)
            .set(DEBRID_CONNECTION.ID, id)
            .onConflict(DEBRID_CONNECTION.ID)
            .doUpdate()
            .set(DEBRID_CONNECTION.SCAN_OPEN, false)
            .execute()
        return id
    }

    // The ciphertext comparison also fences a concurrent reauthorization of this connection.
    fun claimRefresh(connection: ServiceConnectionRecord): ServiceConnectionRecord? = dsl
        .fetchOne(
            """
        UPDATE service_connection SET refresh_lease_id = uuidv7(),
            refresh_lease_until = CURRENT_TIMESTAMP + (? * INTERVAL '1 millisecond')
        WHERE id = ? AND user_id = ? AND credentials = ?
            AND (refresh_lease_until IS NULL OR refresh_lease_until <= CURRENT_TIMESTAMP)
        RETURNING *
    """,
            settings.refreshLease.toMillis(),
            connection.id,
            connection.userId,
            connection.credentials,
        )?.into(SERVICE_CONNECTION)

    fun saveRefreshed(connection: ServiceConnectionRecord, credentials: ByteArray) {
        val changed =
            dsl
                .update(SERVICE_CONNECTION)
                .set(SERVICE_CONNECTION.CREDENTIALS, credentials)
                .setNull(SERVICE_CONNECTION.REFRESH_LEASE_ID)
                .setNull(SERVICE_CONNECTION.REFRESH_LEASE_UNTIL)
                .where(
                    SERVICE_CONNECTION.ID
                        .eq(connection.id)
                        .and(SERVICE_CONNECTION.REFRESH_LEASE_ID.eq(connection.refreshLeaseId))
                        .and(SERVICE_CONNECTION.REFRESH_LEASE_UNTIL.gt(currentOffsetDateTime()))
                        .and(SERVICE_CONNECTION.CREDENTIALS.eq(connection.credentials)),
                ).execute()
        if (changed != 1) {
            throw ConnectionBusy()
        }
    }

    fun releaseRefresh(connection: ServiceConnectionRecord) {
        dsl
            .update(SERVICE_CONNECTION)
            .setNull(SERVICE_CONNECTION.REFRESH_LEASE_ID)
            .setNull(SERVICE_CONNECTION.REFRESH_LEASE_UNTIL)
            .where(
                SERVICE_CONNECTION.ID
                    .eq(connection.id)
                    .and(SERVICE_CONNECTION.REFRESH_LEASE_ID.eq(connection.refreshLeaseId)),
            ).execute()
    }
}
