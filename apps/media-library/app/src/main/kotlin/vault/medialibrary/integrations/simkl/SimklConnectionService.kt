package vault.medialibrary.integrations.simkl

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Service
import vault.medialibrary.connection.ConnectionBusyException
import vault.medialibrary.connection.LinkedAccount
import vault.medialibrary.connection.LinkedAccountRepository
import vault.medialibrary.connection.ProviderConnectionRevoker
import vault.medialibrary.connection.ProviderNotConfiguredException
import vault.medialibrary.connection.refreshOrReuse
import vault.medialibrary.crypto.EncryptedJson
import vault.medialibrary.crypto.EncryptionContext
import vault.medialibrary.crypto.UnreadablePayloadException
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.simkl.SimklOAuthRejectedException
import vault.medialibrary.simkl.account.SimklUserProfile
import vault.medialibrary.simkl.authorization.SimklOAuthClient
import vault.medialibrary.simkl.authorization.SimklTokenResponse
import vault.medialibrary.simkl.sync.SimklCredentials
import vault.medialibrary.watchlist.WatchlistProperties
import vault.medialibrary.watchlist.sync.ActiveSimklConnection
import vault.medialibrary.watchlist.sync.SimklAccountAccess
import java.time.Clock
import java.time.Instant
import java.util.UUID

private val logger = KotlinLogging.logger {}

/** Plain class (not `data class`) so encrypted/decrypted tokens never leak in `toString()`. */
@JsonIgnoreProperties(ignoreUnknown = true)
class SimklStoredToken(
    val accessToken: String,
    val refreshToken: String,
    val scope: String,
    val expiresAt: Instant? = null,
    val displayName: String? = null,
)

/**
 * Manages per-user Tink-encrypted Simkl AUTH V2 connections via Vault's shared `linked_account` table
 * (`ServiceProvider.simkl`) and Postgres refresh leases (`claimRefresh` / `saveRefreshed`).
 * Implements [ProviderConnectionRevoker] so `DELETE /api/connections/{id}` revokes Simkl grants cleanly.
 */
@Service
class SimklConnectionService(
    private val connections: LinkedAccountRepository,
    private val codec: EncryptedJson,
    private val oauth: SimklOAuthClient,
    private val settings: WatchlistProperties,
    private val clock: Clock,
) : ProviderConnectionRevoker,
    SimklAccountAccess {
    override val provider: ServiceProvider = ServiceProvider.simkl

    fun saveConnection(userId: UUID, profile: SimklUserProfile, tokens: SimklTokenResponse): UUID {
        val now = clock.instant()
        val encrypted =
            codec.encrypt(
                SimklStoredToken(
                    accessToken = tokens.accessToken,
                    refreshToken = tokens.refreshToken,
                    scope = tokens.scope,
                    expiresAt = now.plusSeconds(tokens.expiresInSeconds),
                    displayName = profile.displayName,
                ),
                credentialContext(userId, profile.accountId),
            )
        return connections.linkAccount(
            provider = ServiceProvider.simkl,
            userId = userId,
            externalAccountId = profile.accountId,
            credentials = encrypted,
        )
    }

    override fun getValidConnection(userId: UUID, rejected: ActiveSimklConnection?): ActiveSimklConnection? {
        if (!oauth.isConfigured()) {
            throw ProviderNotConfiguredException()
        }
        val row = connections.findSingleAccount(userId, ServiceProvider.simkl) ?: return null
        if (row.reauthorizationRequired) {
            return null
        }
        if (rejected != null && !rejected.matches(row)) {
            return null
        }
        val stored = decode(userId, row) ?: return null
        val refreshThreshold = clock.instant().plus(settings.tokenRefreshLeeway)
        val isFresh = stored.expiresAt != null && stored.expiresAt.isAfter(refreshThreshold)
        if (isFresh && stored.accessToken != rejected?.credentials?.accessToken) {
            return toActive(row, stored)
        }
        return refreshWithLease(userId, row, stored)
    }

    private fun ActiveSimklConnection.matches(row: LinkedAccount) =
        connectionId == row.id && authorizationGeneration == row.authorizationGeneration

    override fun markReauthorizationRequired(userId: UUID, active: ActiveSimklConnection) {
        val row = connections.findOwned(userId, active.connectionId) ?: return
        if (!active.matches(row) || decode(userId, row)?.accessToken != active.credentials.accessToken) {
            return
        }
        connections.markReauthorizationRequired(row)
    }

    override fun revoke(account: LinkedAccount) {
        if (!oauth.isConfigured()) {
            return
        }
        decode(account.userId, account)?.let { stored ->
            oauth.revokeToken(stored.refreshToken)
        }
    }

    private fun refreshWithLease(
        userId: UUID,
        connection: LinkedAccount,
        old: SimklStoredToken,
    ): ActiveSimklConnection? {
        return connections.refreshOrReuse(
            connection,
            unavailable = { null },
            reuse = { current ->
                decode(userId, current)?.let { rotated ->
                    if (rotated.expiresAt == null || !rotated.expiresAt.isAfter(clock.instant())) {
                        throw ConnectionBusyException()
                    }
                    toActive(current, rotated)
                }
            },
        ) { claim ->
            val refreshed =
                try {
                    oauth.refreshToken(old.refreshToken)
                } catch (_: SimklOAuthRejectedException) {
                    logger.atWarn {
                        message = "Simkl refresh rejected; marking reauthorization required"
                        payload = mapOf("userId" to userId)
                    }
                    connections.markReauthorizationRequired(claim, requireNotNull(claim.refreshLeaseId))
                    connections.releaseRefresh(claim)
                    return@refreshOrReuse null
                }

            val updated =
                SimklStoredToken(
                    accessToken = refreshed.accessToken,
                    refreshToken = refreshed.refreshToken,
                    scope = refreshed.scope,
                    expiresAt = clock.instant().plusSeconds(refreshed.expiresInSeconds),
                    displayName = old.displayName,
                )
            connections.saveRefreshed(
                claim,
                codec.encrypt(updated, credentialContext(userId, claim.externalAccountId)),
            )
            toActive(claim, updated)
        }
    }

    private fun decode(userId: UUID, row: LinkedAccount): SimklStoredToken? = try {
        codec.decrypt<SimklStoredToken>(
            row.credentials,
            credentialContext(userId, row.externalAccountId),
        )
    } catch (_: UnreadablePayloadException) {
        connections.markReauthorizationRequired(row)
        null
    }

    private fun toActive(row: LinkedAccount, stored: SimklStoredToken): ActiveSimklConnection = ActiveSimklConnection(
        connectionId = row.id,
        authorizationGeneration = row.authorizationGeneration,
        canWrite = "media:write" in stored.scope.split(' '),
        credentials =
        SimklCredentials(
            accessToken = stored.accessToken,
        ),
        displayName = stored.displayName,
    )

    private fun credentialContext(userId: UUID, accountId: String) =
        EncryptionContext("simkl:account:$userId:$accountId")
}
