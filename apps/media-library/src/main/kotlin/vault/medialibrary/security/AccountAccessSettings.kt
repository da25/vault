package vault.medialibrary.security

import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties("app.real-debrid")
class AccountAccessSettings(val allowedAccountIds: Set<Long> = emptySet())
