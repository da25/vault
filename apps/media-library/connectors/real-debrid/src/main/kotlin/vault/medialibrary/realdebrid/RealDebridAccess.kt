package vault.medialibrary.realdebrid

import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Service
import vault.medialibrary.CredentialCodec
import vault.medialibrary.connection.ConnectionBusy
import vault.medialibrary.connection.ConnectionNotFound
import vault.medialibrary.connection.ConnectionReauthorizationRequired
import vault.medialibrary.connection.ConnectionRepository
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.jooq.tables.records.ServiceConnectionRecord
import vault.medialibrary.withLeaseCleanup
import java.time.Clock
import java.util.UUID

private val logger = KotlinLogging.logger {}

@Service
class RealDebridAccess(
    private val connections: ConnectionRepository,
    private val codec: CredentialCodec,
    private val provider: RealDebridClient,
    private val clock: Clock = Clock.systemUTC(),
) {
    fun <T> authorized(
        userId: UUID,
        connectionId: UUID,
        authorizationGeneration: UUID? = null,
        operation: (String) -> T,
    ): T {
        val connection = connections.findOwned(userId, connectionId) ?: throw ConnectionNotFound()
        if (authorizationGeneration != null &&
            connection.authorizationGeneration != authorizationGeneration
        ) {
            throw ConnectionReauthorizationRequired()
        }
        return authorized(connection, operation)
    }

    fun <T> authorized(connection: ServiceConnectionRecord, operation: (String) -> T): T {
        if (connection.provider != ServiceProvider.real_debrid) {
            throw ConnectionNotFound()
        }
        val credentials = codec.decode(requireNotNull(connection.credentials), RealDebridCredentials::class.java)
        if (!credentials.expiresAt.isAfter(clock.instant())) {
            return fetch(connection, refresh(connection).tokens.accessToken, operation)
        }
        return try {
            operation(credentials.tokens.accessToken)
        } catch (_: RealDebridAuthorizationRejected) {
            fetch(connection, refresh(connection).tokens.accessToken, operation)
        }
    }

    private fun <T> fetch(connection: ServiceConnectionRecord, token: String, operation: (String) -> T): T = try {
        operation(token)
    } catch (_: RealDebridAuthorizationRejected) {
        connections.markReauthorizationRequired(
            requireNotNull(connection.userId),
            requireNotNull(connection.id),
            requireNotNull(connection.authorizationGeneration),
        )
        throw ConnectionReauthorizationRequired()
    }

    private fun refresh(connection: ServiceConnectionRecord): RealDebridCredentials {
        val claim =
            connections.claimRefresh(connection) ?: run {
                // A concurrent request may already have rotated the token. Reuse only the same authorization.
                val current = connections.findOwned(connection.userId!!, connection.id!!) ?: throw ConnectionNotFound()
                if (current.authorizationGeneration != connection.authorizationGeneration) {
                    throw ConnectionReauthorizationRequired()
                }
                if (!requireNotNull(current.credentials).contentEquals(connection.credentials)) {
                    val refreshed = codec.decode(current.credentials!!, RealDebridCredentials::class.java)
                    if (refreshed.expiresAt.isAfter(clock.instant())) {
                        return refreshed
                    }
                }
                throw ConnectionBusy()
            }
        return withLeaseCleanup(release = { connections.releaseRefresh(claim) }) {
            try {
                val old = codec.decode(requireNotNull(claim.credentials), RealDebridCredentials::class.java)
                val tokens =
                    try {
                        provider.refresh(old.client, old.tokens.refreshToken)
                    } catch (_: RealDebridAuthorizationRejected) {
                        connections.markReauthorizationRequired(
                            requireNotNull(connection.userId),
                            requireNotNull(connection.id),
                            requireNotNull(connection.authorizationGeneration),
                        )
                        throw ConnectionReauthorizationRequired()
                    }
                val refreshed = RealDebridCredentials(old.client, tokens, clock.instant().plusSeconds(tokens.expiresIn))
                connections.saveRefreshed(claim, codec.encode(refreshed))
                logger.atInfo {
                    message = "Real-Debrid credentials refreshed"
                    payload = mapOf("connectionId" to connection.id)
                }
                refreshed
            } catch (error: Exception) {
                logger.atWarn {
                    message = "Real-Debrid credential refresh failed"
                    payload = mapOf("connectionId" to connection.id, "failureType" to error.javaClass.simpleName)
                }
                throw error
            }
        }
    }
}
