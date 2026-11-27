package vault.medialibrary.provider

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import reactor.netty.http.client.HttpClient
import reactor.netty.resources.ConnectionProvider
import java.time.Duration

@ConfigurationProperties("app.http.outbound")
class OutboundHttpSettings(
    val poolName: String = "outbound",
    val maxIdleTime: Duration = Duration.ofSeconds(2),
) {
    init {
        require(poolName.isNotBlank()) { "app.http.outbound.pool-name must be nonblank" }
        require(!maxIdleTime.isNegative && !maxIdleTime.isZero) {
            "app.http.outbound.max-idle-time must be positive"
        }
    }
}

/** Shared connection pool for outbound provider HTTP clients (Real-Debrid, TMDB, model APIs). */
@Configuration(proxyBeanMethods = false)
class OutboundHttpConfiguration {
    // Providers silently close idle keep-alive sockets (Real-Debrid within a device-poll interval);
    // reusing one fails with "Connection prematurely closed BEFORE response". Evict them first.
    @Bean(destroyMethod = "dispose")
    fun outboundConnections(settings: OutboundHttpSettings): ConnectionProvider = ConnectionProvider
        .builder(settings.poolName)
        .maxIdleTime(settings.maxIdleTime)
        .build()

    @Bean
    fun clientHttpRequestFactoryBuilder(connections: ConnectionProvider): ClientHttpRequestFactoryBuilder<*> =
        ClientHttpRequestFactoryBuilder.reactor().withHttpClientFactory { HttpClient.create(connections) }
}
