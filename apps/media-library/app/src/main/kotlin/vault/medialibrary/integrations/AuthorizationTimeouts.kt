package vault.medialibrary.integrations

import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.http.client.HttpRedirects
import org.springframework.boot.http.client.autoconfigure.HttpClientsProperties
import org.springframework.boot.http.client.autoconfigure.service.HttpServiceClientProperties
import org.springframework.stereotype.Component
import vault.medialibrary.connection.ConnectionProperties
import vault.medialibrary.http.requireHttpBaseUri
import vault.medialibrary.realdebrid.authorization.DeviceAuthorizationProperties
import vault.medialibrary.realdebrid.client.RealDebridProperties
import vault.medialibrary.simkl.SimklProperties
import java.net.URI
import java.time.Duration

/** Leases must at least cover one provider exchange. Database fencing still guards longer operations. */
@Component
@EnableConfigurationProperties(HttpClientsProperties::class)
class AuthorizationTimeouts(
    connections: ConnectionProperties,
    device: DeviceAuthorizationProperties,
    realDebrid: RealDebridProperties,
    simkl: SimklProperties,
    private val http: HttpClientsProperties,
    private val clients: HttpServiceClientProperties,
) {
    init {
        require(http.redirects == HttpRedirects.DONT_FOLLOW) { "spring.http.clients.redirects must be dont-follow" }
        val oauth = requestBudget() + realDebrid.requestWaitTimeout
        val profile = requestBudget("realdebrid") + realDebrid.requestWaitTimeout
        val approval = maxOf(oauth, profile)
        require(device.authorizationLease > approval) {
            "app.real-debrid.authorization-lease must exceed the Real-Debrid request budget ($approval)"
        }
        require(connections.refreshLease > oauth) {
            "app.connections.refresh-lease must exceed the Real-Debrid OAuth request budget ($oauth)"
        }
        val simklProfile = requestBudget("simkl-authed")
        requestBudget("simkl-public")
        if (simkl.configured) {
            // Nimbus uses the same timeout for connecting and reading.
            val token = simkl.requestTimeout.multipliedBy(2)
            require(connections.refreshLease > token) {
                "app.connections.refresh-lease must exceed the Simkl token request budget ($token)"
            }
            val simklApproval = token + simklProfile + simkl.requestWaitTimeout
            require(simkl.authorizationLease > simklApproval) {
                "app.simkl.authorization-lease must cover token polling and profile lookup ($simklApproval)"
            }
        }
    }

    // Named Spring HTTP services override individual defaults. OAuth uses the base RestClient.
    private fun requestBudget(group: String? = null): Duration {
        val prefix = group?.let { "spring.http.serviceclient.$it" } ?: "spring.http.clients"
        val client = group?.let { clients.get(it) }
        if (group != null) {
            val uri = client?.baseUrl?.let { runCatching { URI.create(it) }.getOrNull() }
            requireHttpBaseUri(requireNotNull(uri) { "$prefix.base-url must be a valid URL" }, "$prefix.base-url")
            require(client.redirects == null || client.redirects == HttpRedirects.DONT_FOLLOW) {
                "$prefix.redirects must be dont-follow"
            }
        }
        val connect = requireNotNull(client?.connectTimeout ?: http.connectTimeout) { "Set $prefix.connect-timeout" }
        val read = requireNotNull(client?.readTimeout ?: http.readTimeout) { "Set $prefix.read-timeout" }
        require(connect >= Duration.ofMillis(1) && read >= Duration.ofMillis(1)) {
            "$prefix connect and read timeouts must be at least 1ms"
        }
        return connect + read
    }
}
