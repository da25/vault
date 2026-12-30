package vault.medialibrary.connection

import org.jooq.DSLContext
import org.jooq.Record
import org.jooq.impl.DSL.field
import org.springframework.dao.DuplicateKeyException
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import vault.medialibrary.connection.provider.AccountCardinality
import vault.medialibrary.connection.provider.accountCardinality
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.jooq.tables.records.LinkedAccountRecord
import vault.medialibrary.jooq.tables.references.INVENTORY_SYNC
import vault.medialibrary.jooq.tables.references.LINKED_ACCOUNT
import vault.medialibrary.persistence.databaseTimestamp
import java.util.UUID

private fun LinkedAccountRecord.snapshot() = LinkedAccount(
    id = requireNotNull(id),
    userId = requireNotNull(userId),
    provider = requireNotNull(provider),
    externalAccountId = requireNotNull(externalAccountId),
    credentials = requireNotNull(credentials),
    authorizationGeneration = requireNotNull(authorizationGeneration),
    reauthorizationRequired = requireNotNull(reauthorizationRequired),
    refreshLeaseId = refreshLeaseId,
)

@Repository
class LinkedAccountRepository(
    private val dsl: DSLContext,
    private val settings: ConnectionProperties,
) {
    private fun summaries(userId: UUID) = dsl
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

    private fun summaryOf(row: Record): Connection {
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

    fun listSummaries(userId: UUID): List<Connection> = summaries(userId)
        .orderBy(LINKED_ACCOUNT.ID)
        .fetch(::summaryOf)

    fun summary(userId: UUID, id: UUID): Connection = summaries(userId)
        .and(LINKED_ACCOUNT.ID.eq(id))
        .fetchOne(::summaryOf) ?: throw ConnectionNotFoundException()

    fun ownedIds(userId: UUID): List<UUID> = dsl
        .select(LINKED_ACCOUNT.ID)
        .from(LINKED_ACCOUNT)
        .where(LINKED_ACCOUNT.USER_ID.eq(userId))
        .orderBy(LINKED_ACCOUNT.ID)
        .fetch { requireNotNull(it.value1()) }

    fun requireOwned(userId: UUID, id: UUID) {
        if (!dsl.fetchExists(LINKED_ACCOUNT, LINKED_ACCOUNT.USER_ID.eq(userId), LINKED_ACCOUNT.ID.eq(id))) {
            throw ConnectionNotFoundException()
        }
    }

    fun hasAccount(userId: UUID, provider: ServiceProvider): Boolean =
        dsl.fetchExists(LINKED_ACCOUNT, LINKED_ACCOUNT.USER_ID.eq(userId), LINKED_ACCOUNT.PROVIDER.eq(provider))

    /** Capture the grant before contacting the provider. A later reconnect must never replace this target. */
    fun reconnectTarget(userId: UUID, provider: ServiceProvider, id: UUID): AuthorizedAccount {
        val generation = dsl
            .select(LINKED_ACCOUNT.AUTHORIZATION_GENERATION)
            .from(LINKED_ACCOUNT)
            .where(LINKED_ACCOUNT.ID.eq(id))
            .and(LINKED_ACCOUNT.USER_ID.eq(userId))
            .and(LINKED_ACCOUNT.PROVIDER.eq(provider))
            .fetchOne(LINKED_ACCOUNT.AUTHORIZATION_GENERATION) ?: throw ConnectionNotFoundException()
        return AuthorizedAccount(OwnerId(userId), LinkedAccountId(id), generation)
    }

    fun findOwned(userId: UUID, id: UUID): LinkedAccount? = dsl
        .selectFrom(LINKED_ACCOUNT)
        .where(
            LINKED_ACCOUNT.ID
                .eq(id)
                .and(LINKED_ACCOUNT.USER_ID.eq(userId)),
        ).fetchOne()
        ?.snapshot()

    fun findSingleAccount(userId: UUID, provider: ServiceProvider): LinkedAccount? = dsl
        .selectFrom(LINKED_ACCOUNT)
        .where(
            LINKED_ACCOUNT.USER_ID
                .eq(userId)
                .and(LINKED_ACCOUNT.PROVIDER.eq(provider)),
        ).fetchOne()
        ?.snapshot()

    fun linkAccount(provider: ServiceProvider, userId: UUID, externalAccountId: String, credentials: ByteArray): UUID =
        try {
            requireNotNull(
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
        } catch (error: DuplicateKeyException) {
            if (provider.accountCardinality == AccountCardinality.SINGLE) {
                throw AccountLimitException()
            }
            throw error
        }

    /** Called inside the link transaction before rotating any credentials. */
    @Transactional(propagation = Propagation.MANDATORY)
    fun lockReconnectTarget(target: AuthorizedAccount, provider: ServiceProvider, externalId: String) {
        dsl
            .select(LINKED_ACCOUNT.ID)
            .from(LINKED_ACCOUNT)
            .where(LINKED_ACCOUNT.ID.eq(target.account.value))
            .and(LINKED_ACCOUNT.USER_ID.eq(target.owner.value))
            .and(LINKED_ACCOUNT.PROVIDER.eq(provider))
            .and(LINKED_ACCOUNT.EXTERNAL_ACCOUNT_ID.eq(externalId))
            .and(LINKED_ACCOUNT.AUTHORIZATION_GENERATION.eq(target.authorizationGeneration))
            .forUpdate()
            .fetchOne() ?: throw ReconnectMismatchException()
    }

    // Refresh rotates credentials without changing the grant generation.
    fun markReauthorizationRequired(account: LinkedAccount, leaseId: UUID? = null) {
        val leaseMatches = if (leaseId == null) {
            LINKED_ACCOUNT.REFRESH_LEASE_ID.isNull.or(LINKED_ACCOUNT.REFRESH_LEASE_UNTIL.le(databaseTimestamp()))
        } else {
            LINKED_ACCOUNT.REFRESH_LEASE_ID
                .eq(leaseId)
                .and(LINKED_ACCOUNT.REFRESH_LEASE_UNTIL.gt(databaseTimestamp()))
        }
        val changed = dsl
            .update(LINKED_ACCOUNT)
            .set(LINKED_ACCOUNT.REAUTHORIZATION_REQUIRED, true)
            .where(LINKED_ACCOUNT.ID.eq(account.id))
            .and(LINKED_ACCOUNT.USER_ID.eq(account.userId))
            .and(LINKED_ACCOUNT.AUTHORIZATION_GENERATION.eq(account.authorizationGeneration))
            .and(LINKED_ACCOUNT.CREDENTIALS.eq(account.credentials))
            .and(leaseMatches)
            .execute()
        if (changed != 1) {
            throw ConnectionBusyException()
        }
    }

    internal fun deleteOwned(account: LinkedAccount) {
        val deleted = dsl
            .deleteFrom(LINKED_ACCOUNT)
            .where(LINKED_ACCOUNT.ID.eq(account.id))
            .and(LINKED_ACCOUNT.USER_ID.eq(account.userId))
            .and(LINKED_ACCOUNT.AUTHORIZATION_GENERATION.eq(account.authorizationGeneration))
            .execute()
        if (deleted != 1) {
            throw ConnectionNotFoundException()
        }
    }

    @Transactional
    fun linkInventoryAccount(
        provider: ServiceProvider,
        userId: UUID,
        externalAccountId: String,
        credentials: ByteArray,
    ): UUID {
        // Always lock the parent account before its inventory sync extension, including reauthorization.
        val id = linkAccount(provider, userId, externalAccountId, credentials)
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
    fun claimRefresh(connection: LinkedAccount): LinkedAccount? = dsl
        .fetchOne(
            """
        UPDATE linked_account SET refresh_lease_id = uuidv7(),
            refresh_lease_until = statement_timestamp() + (? * INTERVAL '1 millisecond')
        WHERE id = ? AND user_id = ? AND credentials = ?
            AND authorization_generation = ? AND NOT reauthorization_required
            AND (refresh_lease_until IS NULL OR refresh_lease_until <= statement_timestamp())
        RETURNING *
    """,
            settings.refreshLease.toMillis(),
            connection.id,
            connection.userId,
            connection.credentials,
            connection.authorizationGeneration,
        )?.into(LINKED_ACCOUNT)
        ?.snapshot()

    fun saveRefreshed(connection: LinkedAccount, credentials: ByteArray) {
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
                        .and(LINKED_ACCOUNT.REFRESH_LEASE_UNTIL.gt(databaseTimestamp()))
                        .and(LINKED_ACCOUNT.CREDENTIALS.eq(connection.credentials)),
                ).execute()
        if (changed != 1) {
            throw ConnectionBusyException()
        }
    }

    fun releaseRefresh(connection: LinkedAccount) {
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
