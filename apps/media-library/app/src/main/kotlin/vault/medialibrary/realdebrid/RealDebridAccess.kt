package vault.medialibrary.realdebrid

import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Service
import vault.medialibrary.connection.ConnectionBusyException
import vault.medialibrary.connection.ConnectionNotFoundException
import vault.medialibrary.connection.ConnectionReauthorizationRequiredException
import vault.medialibrary.connection.LinkedAccount
import vault.medialibrary.connection.LinkedAccountRepository
import vault.medialibrary.connection.refreshOrReuse
import vault.medialibrary.crypto.EncryptedJson
import vault.medialibrary.crypto.UnreadablePayloadException
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.realdebrid.client.RealDebridAuthorizationException
import vault.medialibrary.realdebrid.client.RealDebridOAuthClient
import java.time.Clock

private val logger = KotlinLogging.logger {}

@Service
class RealDebridAccess(
    private val connections: LinkedAccountRepository,
    private val codec: EncryptedJson,
    private val oauth: RealDebridOAuthClient,
    private val clock: Clock,
) {
    fun <T> authorized(connection: LinkedAccount, operation: (String) -> T): T {
        if (connection.provider != ServiceProvider.real_debrid) {
            throw ConnectionNotFoundException()
        }
        if (connection.reauthorizationRequired) {
            throw ConnectionReauthorizationRequiredException()
        }
        val credentials = credentialsFor(connection)
        if (!credentials.expiresAt.isAfter(clock.instant())) {
            return withRefreshedToken(refresh(connection, credentials), operation)
        }
        return try {
            operation(credentials.tokens.accessToken)
        } catch (_: RealDebridAuthorizationException) {
            withRefreshedToken(refresh(connection, credentials), operation)
        }
    }

    private class RefreshedAccess(
        val account: LinkedAccount,
        val token: String,
    )

    private fun <T> withRefreshedToken(access: RefreshedAccess, operation: (String) -> T): T = try {
        operation(access.token)
    } catch (_: RealDebridAuthorizationException) {
        requireReauthorization(access.account)
    }

    private fun credentialsFor(account: LinkedAccount): RealDebridCredentials = try {
        codec.decrypt<RealDebridCredentials>(account.credentials, account.credentialContext())
    } catch (_: UnreadablePayloadException) {
        requireReauthorization(account)
    }

    private fun requireReauthorization(account: LinkedAccount): Nothing {
        connections.markReauthorizationRequired(account)
        throw ConnectionReauthorizationRequiredException()
    }

    private fun refresh(connection: LinkedAccount, old: RealDebridCredentials): RefreshedAccess =
        connections.refreshOrReuse(
            connection,
            unavailable = { current ->
                if (current == null) {
                    throw ConnectionNotFoundException()
                }
                throw ConnectionReauthorizationRequiredException()
            },
            reuse = { current ->
                val refreshed = credentialsFor(current)
                if (!refreshed.expiresAt.isAfter(clock.instant())) {
                    throw ConnectionBusyException()
                }
                RefreshedAccess(current, refreshed.tokens.accessToken)
            },
        ) { claim ->
            try {
                val tokens =
                    try {
                        oauth.refresh(old.client, old.tokens.refreshToken)
                    } catch (_: RealDebridAuthorizationException) {
                        connections.markReauthorizationRequired(claim, requireNotNull(claim.refreshLeaseId))
                        throw ConnectionReauthorizationRequiredException()
                    }
                val refreshed = RealDebridCredentials(old.client, tokens, clock.instant().plusSeconds(tokens.expiresIn))
                val encrypted = codec.encrypt(refreshed, claim.credentialContext())
                connections.saveRefreshed(claim, encrypted)
                logger.atInfo {
                    message = "Real-Debrid credentials refreshed"
                    payload = mapOf("connectionId" to connection.id)
                }
                RefreshedAccess(connection.copy(credentials = encrypted), tokens.accessToken)
            } catch (error: Exception) {
                logger.atWarn {
                    message = "Real-Debrid credential refresh failed"
                    payload = mapOf("connectionId" to connection.id, "failureType" to error.javaClass.simpleName)
                }
                throw error
            }
        }
}

private fun LinkedAccount.credentialContext() = credentialContext(userId, externalAccountId)
