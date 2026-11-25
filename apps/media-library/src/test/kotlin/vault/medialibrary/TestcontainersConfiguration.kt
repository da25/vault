package vault.medialibrary

import com.github.dockerjava.api.model.ExposedPort
import com.github.dockerjava.api.model.PortBinding
import com.github.dockerjava.api.model.Ports.Binding
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName

@TestConfiguration(proxyBeanMethods = false)
internal class TestcontainersConfiguration {

    @Bean(destroyMethod = "close")
    fun realDebridStub(): TestRealDebrid = ApplicationIntegrationTest.sharedProvider

    @Bean
    @ServiceConnection
    fun postgresContainer(): PostgreSQLContainer = PostgreSQLContainer(DockerImageName.parse("postgres:18"))
        .withCreateContainerCmdModifier { command ->
            command.hostConfig?.withPortBindings(
                PortBinding(Binding.bindIpAndPort("127.0.0.1", 0), ExposedPort(5432)),
            )
        }
}
