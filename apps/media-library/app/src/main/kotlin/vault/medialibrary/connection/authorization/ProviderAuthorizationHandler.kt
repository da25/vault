package vault.medialibrary.connection.authorization

import vault.medialibrary.connection.AuthorizedAccount
import vault.medialibrary.jooq.enums.ServiceProvider
import java.util.UUID

/** Provider-specific device authorization handler plugged into `/api/connection-authorizations`. */
interface ProviderAuthorizationHandler {
    val provider: ServiceProvider

    fun start(userId: UUID, target: AuthorizedAccount? = null): ConnectionAuthorization.Pending

    fun find(userId: UUID, attemptId: UUID): ConnectionAuthorization?

    fun complete(userId: UUID, attemptId: UUID): ConnectionAuthorization?

    fun cancel(userId: UUID, attemptId: UUID): Boolean
}
