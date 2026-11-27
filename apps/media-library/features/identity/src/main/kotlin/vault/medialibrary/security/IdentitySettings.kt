package vault.medialibrary.security

import org.springframework.boot.context.properties.ConfigurationProperties
import vault.medialibrary.requireRelativeAppPath

@ConfigurationProperties("app.identity")
class IdentitySettings(
    val loginPage: String = "/",
    val loginSuccessUrl: String = "/",
    val loginFailureUrl: String = "/?login=failed",
) {
    init {
        requireRelativeAppPath(loginPage, "app.identity.login-page")
        requireRelativeAppPath(loginSuccessUrl, "app.identity.login-success-url")
        requireRelativeAppPath(loginFailureUrl, "app.identity.login-failure-url")
    }
}
