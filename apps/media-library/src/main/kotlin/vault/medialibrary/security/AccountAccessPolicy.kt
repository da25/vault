package vault.medialibrary.security

import org.springframework.security.access.AccessDeniedException
import org.springframework.stereotype.Component
import vault.medialibrary.realdebrid.RealDebridSettings

@Component
class AccountAccessPolicy(private val settings: RealDebridSettings) {
    fun allows(accountId: Long): Boolean = accountId in settings.allowedAccountIds

    fun requireAllowed(accountId: Long) {
        if (!allows(accountId)) {
            throw AccessDeniedException("Real-Debrid account $accountId is not in the operator's allowlist")
        }
    }
}
