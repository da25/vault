package vault.medialibrary.identity.security

import org.springframework.boot.context.properties.ConfigurationProperties
import java.net.URI

@ConfigurationProperties("app.identity")
internal class IdentityProperties(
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

private fun requireRelativeAppPath(path: String, propertyName: String) {
    val uri = runCatching { URI.create(path) }.getOrNull()
    require(uri != null && path.startsWith("/") && !path.startsWith("//") && uri.rawAuthority == null) {
        "$propertyName must be a valid relative application path"
    }
}
