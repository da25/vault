package vault.medialibrary.connection

import org.jooq.DSLContext
import org.jooq.impl.DSL.currentOffsetDateTime
import org.jooq.impl.DSL.field
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.util.UriComponentsBuilder
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.jooq.tables.records.LinkedAccountRecord
import vault.medialibrary.jooq.tables.references.INVENTORY_SYNC
import vault.medialibrary.jooq.tables.references.LINKED_ACCOUNT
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
            LINKED_ACCOUNT.ID,
            LINKED_ACCOUNT.EXTERNAL_ACCOUNT_ID,
            LINKED_ACCOUNT.PROVIDER,
            LINKED_ACCOUNT.REAUTHORIZATION_REQUIRED,
            INVENTORY_SYNC.LAST_SYNCED_AT,
        ).from(LINKED_ACCOUNT)
        .leftJoin(INVENTORY_SYNC)
        .on(INVENTORY_SYNC.ACCOUNT_ID.eq(LINKED_ACCOUNT.ID))
        .where(LINKED_ACCOUNT.USER_ID.eq(userId))
        .orderBy(LINKED_ACCOUNT.ID)
        .fetch { row ->
            val provider = requireNotNull(row[LINKED_ACCOUNT.PROVIDER])
            val externalAccountId = requireNotNull(row[LINKED_ACCOUNT.EXTERNAL_ACCOUNT_ID])
            Connection(
                id = requireNotNull(row[LINKED_ACCOUNT.ID]),
                externalAccountId = externalAccountId,
                provider = provider,
                status =
                if (row[LINKED_ACCOUNT.REAUTHORIZATION_REQUIRED] == true) {
                    ConnectionStatus.REAUTHORIZATION_REQUIRED
                } else {
                    ConnectionStatus.ACTIVE
                },
                lastSyncedAt = row[INVENTORY_SYNC.LAST_SYNCED_AT]?.toInstant(),
                accountUrl = provider.accountUrl(externalAccountId),
            )
        }

    fun findOwned(userId: UUID, id: UUID): LinkedAccountRecord? = dsl
        .selectFrom(LINKED_ACCOUNT)
        .where(
            LINKED_ACCOUNT.ID
                .eq(id)
                .and(LINKED_ACCOUNT.USER_ID.eq(userId)),
        ).fetchOne()

    fun findByUserAndProvider(userId: UUID, provider: ServiceProvider): LinkedAccountRecord? = dsl
        .selectFrom(LINKED_ACCOUNT)
        .where(
            LINKED_ACCOUNT.USER_ID
                .eq(userId)
                .and(LINKED_ACCOUNT.PROVIDER.eq(provider)),
        ).orderBy(LINKED_ACCOUNT.ID)
        .limit(1)
        .fetchOne()

    fun connectProvider(
        provider: ServiceProvider,
        userId: UUID,
        externalAccountId: String,
        credentials: ByteArray,
    ): UUID = requireNotNull(
        dsl
            .insertInto(LINKED_ACCOUNT)
            .set(LINKED_ACCOUNT.USER_ID, userId)
            .set(LINKED_ACCOUNT.PROVIDER, provider)
            .set(LINKED_ACCOUNT.EXTERNAL_ACCOUNT_ID, externalAccountId)
            .set(LINKED_ACCOUNT.CREDENTIALS, credentials)
            .set(LINKED_ACCOUNT.REAUTHORIZATION_REQUIRED, false)
            .onConflict(
                LINKED_ACCOUNT.USER_ID,
                LINKED_ACCOUNT.PROVIDER,
                LINKED_ACCOUNT.EXTERNAL_ACCOUNT_ID,
            ).doUpdate()
            .set(LINKED_ACCOUNT.CREDENTIALS, credentials)
            .set(LINKED_ACCOUNT.AUTHORIZATION_GENERATION, field("uuidv7()", UUID::class.java))
            .set(LINKED_ACCOUNT.REAUTHORIZATION_REQUIRED, false)
            .setNull(LINKED_ACCOUNT.REFRESH_LEASE_ID)
            .setNull(LINKED_ACCOUNT.REFRESH_LEASE_UNTIL)
            .returningResult(LINKED_ACCOUNT.ID)
            .fetchSingle(LINKED_ACCOUNT.ID),
    )

    fun summary(userId: UUID, id: UUID): Connection {
        val row =
            dsl
                .select(
                    LINKED_ACCOUNT.ID,
                    LINKED_ACCOUNT.EXTERNAL_ACCOUNT_ID,
                    LINKED_ACCOUNT.PROVIDER,
                    LINKED_ACCOUNT.REAUTHORIZATION_REQUIRED,
                    INVENTORY_SYNC.LAST_SYNCED_AT,
                ).from(LINKED_ACCOUNT)
                .leftJoin(INVENTORY_SYNC)
                .on(INVENTORY_SYNC.ACCOUNT_ID.eq(LINKED_ACCOUNT.ID))
                .where(
                    LINKED_ACCOUNT.ID
                        .eq(id)
                        .and(LINKED_ACCOUNT.USER_ID.eq(userId)),
                ).fetchOne() ?: throw ConnectionNotFound()
        val provider = requireNotNull(row[LINKED_ACCOUNT.PROVIDER])
        val externalAccountId = requireNotNull(row[LINKED_ACCOUNT.EXTERNAL_ACCOUNT_ID])
        return Connection(
            id = requireNotNull(row[LINKED_ACCOUNT.ID]),
            externalAccountId = externalAccountId,
            provider = provider,
            status =
            if (row[LINKED_ACCOUNT.REAUTHORIZATION_REQUIRED] == true) {
                ConnectionStatus.REAUTHORIZATION_REQUIRED
            } else {
                ConnectionStatus.ACTIVE
            },
            lastSyncedAt = row[INVENTORY_SYNC.LAST_SYNCED_AT]?.toInstant(),
            accountUrl = provider.accountUrl(externalAccountId),
        )
    }

    fun markReauthorizationRequired(userId: UUID, connectionId: UUID, authorizationGeneration: UUID) {
        dsl
            .update(LINKED_ACCOUNT)
            .set(LINKED_ACCOUNT.REAUTHORIZATION_REQUIRED, true)
            .where(
                LINKED_ACCOUNT.ID
                    .eq(connectionId)
                    .and(LINKED_ACCOUNT.USER_ID.eq(userId))
                    .and(LINKED_ACCOUNT.AUTHORIZATION_GENERATION.eq(authorizationGeneration)),
            ).execute()
    }

    fun deleteOwned(userId: UUID, id: UUID) {
        val deleted =
            dsl
                .deleteFrom(LINKED_ACCOUNT)
                .where(
                    LINKED_ACCOUNT.ID
                        .eq(id)
                        .and(LINKED_ACCOUNT.USER_ID.eq(userId)),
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
        // Always lock the parent account before its inventory sync extension, including reauthorization.
        val id = connectProvider(provider, userId, externalAccountId, credentials)
        dsl
            .insertInto(INVENTORY_SYNC)
            .set(INVENTORY_SYNC.ACCOUNT_ID, id)
            .onConflict(INVENTORY_SYNC.ACCOUNT_ID)
            .doUpdate()
            .set(INVENTORY_SYNC.SCAN_OPEN, false)
            .execute()
        return id
    }

    // The ciphertext comparison also fences a concurrent reauthorization of this connection.
    fun claimRefresh(connection: LinkedAccountRecord): LinkedAccountRecord? = dsl
        .fetchOne(
            """
        UPDATE linked_account SET refresh_lease_id = uuidv7(),
            refresh_lease_until = CURRENT_TIMESTAMP + (? * INTERVAL '1 millisecond')
        WHERE id = ? AND user_id = ? AND credentials = ?
            AND (refresh_lease_until IS NULL OR refresh_lease_until <= CURRENT_TIMESTAMP)
        RETURNING *
    """,
            settings.refreshLease.toMillis(),
            connection.id,
            connection.userId,
            connection.credentials,
        )?.into(LINKED_ACCOUNT)

    fun saveRefreshed(connection: LinkedAccountRecord, credentials: ByteArray) {
        val changed =
            dsl
                .update(LINKED_ACCOUNT)
                .set(LINKED_ACCOUNT.CREDENTIALS, credentials)
                .setNull(LINKED_ACCOUNT.REFRESH_LEASE_ID)
                .setNull(LINKED_ACCOUNT.REFRESH_LEASE_UNTIL)
                .where(
                    LINKED_ACCOUNT.ID
                        .eq(connection.id)
                        .and(LINKED_ACCOUNT.REFRESH_LEASE_ID.eq(connection.refreshLeaseId))
                        .and(LINKED_ACCOUNT.REFRESH_LEASE_UNTIL.gt(currentOffsetDateTime()))
                        .and(LINKED_ACCOUNT.CREDENTIALS.eq(connection.credentials)),
                ).execute()
        if (changed != 1) {
            throw ConnectionBusy()
        }
    }

    fun releaseRefresh(connection: LinkedAccountRecord) {
        dsl
            .update(LINKED_ACCOUNT)
            .setNull(LINKED_ACCOUNT.REFRESH_LEASE_ID)
            .setNull(LINKED_ACCOUNT.REFRESH_LEASE_UNTIL)
            .where(
                LINKED_ACCOUNT.ID
                    .eq(connection.id)
                    .and(LINKED_ACCOUNT.REFRESH_LEASE_ID.eq(connection.refreshLeaseId)),
            ).execute()
    }
}
