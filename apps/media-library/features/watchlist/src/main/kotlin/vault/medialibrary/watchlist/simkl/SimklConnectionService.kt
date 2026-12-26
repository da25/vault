package vault.medialibrary.watchlist.simkl

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Service
import vault.medialibrary.CredentialCodec
import vault.medialibrary.connection.ConnectionBusy
import vault.medialibrary.connection.ConnectionRepository
import vault.medialibrary.connection.ProviderConnectionRevoker
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.jooq.tables.records.ServiceConnectionRecord
import vault.medialibrary.simkl.SimklCredentials
import vault.medialibrary.simkl.SimklOAuthClient
import vault.medialibrary.simkl.SimklOAuthRejectedException
import vault.medialibrary.simkl.SimklSettings
import vault.medialibrary.simkl.SimklTokenResponse
import vault.medialibrary.simkl.SimklUserProfile
import vault.medialibrary.withLeaseCleanup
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

class ActiveSimklConnection(
    val connectionId: UUID,
    val authorizationGeneration: UUID,
    val credentials: SimklCredentials,
    val displayName: String?,
)

/**
 * Manages per-user Tink-encrypted Simkl AUTH V2 connections via Vault's shared `service_connection` table
 * (`ServiceProvider.simkl`) and Postgres refresh leases (`claimRefresh` / `saveRefreshed`).
 * Implements [ProviderConnectionRevoker] so `DELETE /api/connections/{id}` revokes Simkl grants cleanly.
 */
@Service
class SimklConnectionService(
    private val connections: ConnectionRepository,
    private val codec: CredentialCodec,
    private val oauth: SimklOAuthClient,
    private val settings: SimklSettings,
    private val clock: Clock = Clock.systemUTC(),
) : ProviderConnectionRevoker {
    override val provider: ServiceProvider = ServiceProvider.simkl

    fun saveConnection(userId: UUID, profile: SimklUserProfile, tokens: SimklTokenResponse): UUID {
        val now = clock.instant()
        val encrypted =
            codec.encode(
                SimklStoredToken(
                    accessToken = tokens.accessToken,
                    refreshToken = tokens.refreshToken,
                    scope = tokens.scope,
                    expiresAt = now.plusSeconds(tokens.expiresInSeconds),
                    displayName = profile.displayName,
                ),
                associatedData(userId),
            )
        return connections.connectProvider(
            provider = ServiceProvider.simkl,
            userId = userId,
            externalAccountId = profile.accountId,
            credentials = encrypted,
        )
    }

    fun getValidConnection(userId: UUID, forceRefresh: Boolean = false): ActiveSimklConnection? {
        if (!oauth.isConfigured()) {
            return null
        }
        val row = connections.findByUserAndProvider(userId, ServiceProvider.simkl) ?: return null
        if (row.reauthorizationRequired == true) {
            return null
        }
        val stored = decode(userId, row) ?: return null
        val refreshThreshold = clock.instant().plus(settings.tokenRefreshLeeway)
        val isFresh = stored.expiresAt != null && stored.expiresAt.isAfter(refreshThreshold)
        if (!forceRefresh && isFresh) {
            return toActive(row, stored)
        }
        return refreshWithLease(userId, row)
    }

    fun markReauthorizationRequired(userId: UUID, active: ActiveSimklConnection) {
        connections.markReauthorizationRequired(userId, active.connectionId, active.authorizationGeneration)
    }

    override fun revoke(userId: UUID, connection: ServiceConnectionRecord) {
        decode(userId, connection)?.let { stored ->
            oauth.revokeToken(stored.refreshToken)
        }
    }

    private fun refreshWithLease(userId: UUID, connection: ServiceConnectionRecord): ActiveSimklConnection? {
        val claim =
            connections.claimRefresh(connection) ?: run {
                val current = connections.findOwned(userId, requireNotNull(connection.id)) ?: return null
                if (current.reauthorizationRequired == true ||
                    current.authorizationGeneration != connection.authorizationGeneration
                ) {
                    return null
                }
                if (!requireNotNull(current.credentials).contentEquals(connection.credentials)) {
                    val rotated = decode(userId, current) ?: return null
                    if (rotated.expiresAt != null && rotated.expiresAt.isAfter(clock.instant())) {
                        return toActive(current, rotated)
                    }
                }
                throw ConnectionBusy()
            }
        return withLeaseCleanup(release = { connections.releaseRefresh(claim) }) {
            val old = decode(userId, claim)
            if (old == null) {
                connections.releaseRefresh(claim)
                return@withLeaseCleanup null
            }
            val refreshed =
                try {
                    oauth.refreshToken(old.refreshToken)
                } catch (_: SimklOAuthRejectedException) {
                    logger.atWarn {
                        message = "Simkl refresh rejected; marking reauthorization required"
                        payload = mapOf("userId" to userId)
                    }
                    connections.markReauthorizationRequired(
                        userId,
                        requireNotNull(claim.id),
                        requireNotNull(claim.authorizationGeneration),
                    )
                    connections.releaseRefresh(claim)
                    return@withLeaseCleanup null
                }

            val updated =
                SimklStoredToken(
                    accessToken = refreshed.accessToken,
                    refreshToken = refreshed.refreshToken,
                    scope = refreshed.scope,
                    expiresAt = clock.instant().plusSeconds(refreshed.expiresInSeconds),
                    displayName = old.displayName,
                )
            connections.saveRefreshed(claim, codec.encode(updated, associatedData(userId)))
            toActive(claim, updated)
        }
    }

    private fun decode(userId: UUID, row: ServiceConnectionRecord): SimklStoredToken? = try {
        codec.decode(requireNotNull(row.credentials), SimklStoredToken::class.java, associatedData(userId))
    } catch (ex: Exception) {
        logger.atWarn {
            message = "Could not decrypt Simkl credentials"
            payload = mapOf("userId" to userId, "errorType" to ex.javaClass.simpleName)
        }
        null
    }

    private fun toActive(row: ServiceConnectionRecord, stored: SimklStoredToken): ActiveSimklConnection =
        ActiveSimklConnection(
            connectionId = requireNotNull(row.id),
            authorizationGeneration = requireNotNull(row.authorizationGeneration),
            credentials =
            SimklCredentials(
                accessToken = stored.accessToken,
                simklAccountId = requireNotNull(row.externalAccountId),
            ),
            displayName = stored.displayName,
        )

    private fun associatedData(userId: UUID): ByteArray = "simkl:$userId".toByteArray(Charsets.UTF_8)
}
