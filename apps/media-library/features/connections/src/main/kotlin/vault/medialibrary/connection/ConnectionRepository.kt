package vault.medialibrary.connection

import org.jooq.DSLContext
import org.jooq.impl.DSL.currentOffsetDateTime
import org.jooq.impl.DSL.field
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.util.UriComponentsBuilder
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.jooq.tables.records.ServiceConnectionRecord
import vault.medialibrary.jooq.tables.references.DEBRID_CONNECTION
import vault.medialibrary.jooq.tables.references.SERVICE_CONNECTION
import java.net.URI
import java.time.Instant
import java.util.UUID

enum class ConnectionStatus {
    ACTIVE,
    REAUTHORIZATION_REQUIRED,
}

data class Connection(
    val id: UUID,
    val externalAccountId: String,
    val provider: ServiceProvider,
    val status: ConnectionStatus = ConnectionStatus.ACTIVE,
    val lastSyncedAt: Instant? = null,
    val accountUrl: URI? = null,
)

private fun ServiceProvider.accountUrl(externalAccountId: String): URI = when (this) {
    ServiceProvider.real_debrid -> URI.create("https://real-debrid.com/account")

    ServiceProvider.simkl ->
        UriComponentsBuilder
            .fromUriString("https://simkl.com/{id}/")
            .buildAndExpand(externalAccountId)
            .encode()
            .toUri()
}

@Repository
class ConnectionRepository(
    private val dsl: DSLContext,
    private val settings: ConnectionSettings,
) {
    fun findByUserId(userId: UUID): List<Connection> = dsl
        .select(
            SERVICE_CONNECTION.ID,
            SERVICE_CONNECTION.EXTERNAL_ACCOUNT_ID,
            SERVICE_CONNECTION.PROVIDER,
            SERVICE_CONNECTION.REAUTHORIZATION_REQUIRED,
            DEBRID_CONNECTION.LAST_SYNCED_AT,
        ).from(SERVICE_CONNECTION)
        .leftJoin(DEBRID_CONNECTION)
        .on(DEBRID_CONNECTION.ID.eq(SERVICE_CONNECTION.ID))
        .where(SERVICE_CONNECTION.USER_ID.eq(userId))
        .orderBy(SERVICE_CONNECTION.ID)
        .fetch { row ->
            val provider = requireNotNull(row[SERVICE_CONNECTION.PROVIDER])
            val externalAccountId = requireNotNull(row[SERVICE_CONNECTION.EXTERNAL_ACCOUNT_ID])
            Connection(
                id = requireNotNull(row[SERVICE_CONNECTION.ID]),
                externalAccountId = externalAccountId,
                provider = provider,
                status =
                if (row[SERVICE_CONNECTION.REAUTHORIZATION_REQUIRED] == true) {
                    ConnectionStatus.REAUTHORIZATION_REQUIRED
                } else {
                    ConnectionStatus.ACTIVE
                },
                lastSyncedAt = row[DEBRID_CONNECTION.LAST_SYNCED_AT]?.toInstant(),
                accountUrl = provider.accountUrl(externalAccountId),
            )
        }

    fun findOwned(userId: UUID, id: UUID): ServiceConnectionRecord? = dsl
        .selectFrom(SERVICE_CONNECTION)
        .where(
            SERVICE_CONNECTION.ID
                .eq(id)
                .and(SERVICE_CONNECTION.USER_ID.eq(userId)),
        ).fetchOne()

    fun findByUserAndProvider(userId: UUID, provider: ServiceProvider): ServiceConnectionRecord? = dsl
        .selectFrom(SERVICE_CONNECTION)
        .where(
            SERVICE_CONNECTION.USER_ID
                .eq(userId)
                .and(SERVICE_CONNECTION.PROVIDER.eq(provider)),
        ).orderBy(SERVICE_CONNECTION.ID)
        .limit(1)
        .fetchOne()

    fun connectProvider(
        provider: ServiceProvider,
        userId: UUID,
        externalAccountId: String,
        credentials: ByteArray,
    ): UUID = requireNotNull(
        dsl
            .insertInto(SERVICE_CONNECTION)
            .set(SERVICE_CONNECTION.USER_ID, userId)
            .set(SERVICE_CONNECTION.PROVIDER, provider)
            .set(SERVICE_CONNECTION.EXTERNAL_ACCOUNT_ID, externalAccountId)
            .set(SERVICE_CONNECTION.CREDENTIALS, credentials)
            .set(SERVICE_CONNECTION.REAUTHORIZATION_REQUIRED, false)
            .onConflict(
                SERVICE_CONNECTION.USER_ID,
                SERVICE_CONNECTION.PROVIDER,
                SERVICE_CONNECTION.EXTERNAL_ACCOUNT_ID,
            ).doUpdate()
            .set(SERVICE_CONNECTION.CREDENTIALS, credentials)
            .set(SERVICE_CONNECTION.AUTHORIZATION_GENERATION, field("uuidv7()", UUID::class.java))
            .set(SERVICE_CONNECTION.REAUTHORIZATION_REQUIRED, false)
            .setNull(SERVICE_CONNECTION.REFRESH_LEASE_ID)
            .setNull(SERVICE_CONNECTION.REFRESH_LEASE_UNTIL)
            .returningResult(SERVICE_CONNECTION.ID)
            .fetchSingle(SERVICE_CONNECTION.ID),
    )

    fun summary(userId: UUID, id: UUID): Connection {
        val row =
            dsl
                .select(
                    SERVICE_CONNECTION.ID,
                    SERVICE_CONNECTION.EXTERNAL_ACCOUNT_ID,
                    SERVICE_CONNECTION.PROVIDER,
                    SERVICE_CONNECTION.REAUTHORIZATION_REQUIRED,
                    DEBRID_CONNECTION.LAST_SYNCED_AT,
                ).from(SERVICE_CONNECTION)
                .leftJoin(DEBRID_CONNECTION)
                .on(DEBRID_CONNECTION.ID.eq(SERVICE_CONNECTION.ID))
                .where(
                    SERVICE_CONNECTION.ID
                        .eq(id)
                        .and(SERVICE_CONNECTION.USER_ID.eq(userId)),
                ).fetchOne() ?: throw ConnectionNotFound()
        val provider = requireNotNull(row[SERVICE_CONNECTION.PROVIDER])
        val externalAccountId = requireNotNull(row[SERVICE_CONNECTION.EXTERNAL_ACCOUNT_ID])
        return Connection(
            id = requireNotNull(row[SERVICE_CONNECTION.ID]),
            externalAccountId = externalAccountId,
            provider = provider,
            status =
            if (row[SERVICE_CONNECTION.REAUTHORIZATION_REQUIRED] == true) {
                ConnectionStatus.REAUTHORIZATION_REQUIRED
            } else {
                ConnectionStatus.ACTIVE
            },
            lastSyncedAt = row[DEBRID_CONNECTION.LAST_SYNCED_AT]?.toInstant(),
            accountUrl = provider.accountUrl(externalAccountId),
        )
    }

    fun markReauthorizationRequired(userId: UUID, connectionId: UUID, authorizationGeneration: UUID) {
        dsl
            .update(SERVICE_CONNECTION)
            .set(SERVICE_CONNECTION.REAUTHORIZATION_REQUIRED, true)
            .where(
                SERVICE_CONNECTION.ID
                    .eq(connectionId)
                    .and(SERVICE_CONNECTION.USER_ID.eq(userId))
                    .and(SERVICE_CONNECTION.AUTHORIZATION_GENERATION.eq(authorizationGeneration)),
            ).execute()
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
        // Always lock the service parent before its debrid extension, including reauthorization.
        val id = connectProvider(provider, userId, externalAccountId, credentials)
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
