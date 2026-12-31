package vault.medialibrary

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.http.client.autoconfigure.service.HttpServiceClientPropertiesAutoConfiguration
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import vault.medialibrary.connection.ConnectionProperties
import vault.medialibrary.integrations.AuthorizationTimeouts
import vault.medialibrary.operations.BuildMetadata
import vault.medialibrary.realdebrid.authorization.DeviceAuthorizationProperties
import vault.medialibrary.realdebrid.client.RealDebridProperties
import vault.medialibrary.simkl.SimklProperties

class RuntimeProfilesTests {
    @TestConfiguration(proxyBeanMethods = false)
    @EnableConfigurationProperties(
        BuildMetadata::class,
        ConnectionProperties::class,
        DeviceAuthorizationProperties::class,
        RealDebridProperties::class,
        SimklProperties::class,
    )
    class RuntimeConfiguration

    private val runner = ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(HttpServiceClientPropertiesAutoConfiguration::class.java))
        .withUserConfiguration(RuntimeConfiguration::class.java, AuthorizationTimeouts::class.java)
        .withInitializer(ConfigDataApplicationContextInitializer())
        .withPropertyValues("spring.config.location=classpath:application.yaml")

    @Test
    fun `leases must allow the configured provider calls to finish`() {
        val configured = runner.withPropertyValues("spring.profiles.active=test", "app.simkl.client-id=synthetic")
        configured.run { assertThat(it).hasNotFailed() }
        for (key in listOf(
            "connections.refresh-lease",
            "real-debrid.authorization-lease",
            "simkl.authorization-lease",
        )) {
            configured.withPropertyValues("app.$key=10s").run { context ->
                assertThat(context).hasFailed()
                assertThat(context.startupFailure).hasStackTraceContaining("app.$key must")
            }
        }
    }

    @Test
    fun `named provider overrides cannot bypass HTTP safety or lease checks`() {
        val configured = runner.withPropertyValues("spring.profiles.active=test", "app.simkl.client-id=synthetic")
        for ((property, expected) in mapOf(
            "realdebrid.read-timeout=60s" to "app.real-debrid.authorization-lease",
            "simkl-authed.connect-timeout=40s" to "app.simkl.authorization-lease",
            "simkl-public.read-timeout=0ms" to "simkl-public",
            "realdebrid.redirects=follow" to "realdebrid.redirects",
            "simkl-authed.base-url=https://example.org/?token=private" to "simkl-authed.base-url",
        )) {
            configured.withPropertyValues("spring.http.serviceclient.$property").run { context ->
                assertThat(context).hasFailed()
                assertThat(context.startupFailure).hasStackTraceContaining(expected)
            }
        }
    }

    @Test
    fun `local OIDC combines with local storage and a loopback listener`() {
        runner
            .withPropertyValues(
                "spring.profiles.active=local,local-oidc",
                "GOOGLE_CLIENT_ID=unrelated-google-client",
                "GOOGLE_CLIENT_SECRET=unrelated-google-secret",
            ).run { context ->
                val env = context.environment
                assertThat(env.getProperty("spring.docker.compose.enabled")).isEqualTo("true")
                val registration = "spring.security.oauth2.client.registration.google"
                assertThat(env.getProperty("$registration.client-id")).isEqualTo("local-client")
                assertThat(env.getProperty("$registration.client-secret")).isEqualTo("local-secret")
                assertThat(env.getProperty("spring.docker.compose.profiles.active")).isEqualTo("local-oidc")
                assertThat(env.getProperty("server.address")).isEqualTo("127.0.0.1")
                assertThat(env.getProperty("server.servlet.session.cookie.secure")).isEqualTo("false")
            }
    }

    @Test
    fun `cloud API can disable workers without enabling local services`() {
        runner
            .withPropertyValues(
                "spring.profiles.active=gcp",
                "TEMPORAL_START_WORKERS=false",
                "APP_BUILD_SHA=abc1234",
                "K_REVISION=revision-1",
            ).run { context ->
                val env = context.environment
                val build = context.getBean(BuildMetadata::class.java)
                assertThat(build.commit).isEqualTo("abc1234")
                assertThat(build.cloudRunRevision).isEqualTo("revision-1")
                assertThat(env.getProperty("spring.temporal.start-workers")).isEqualTo("false")
                assertThat(env.getProperty("spring.docker.compose.enabled")).isEqualTo("false")
                assertThat(env.getProperty("server.servlet.session.cookie.secure")).isEqualTo("true")
                assertThat(env.getProperty("springdoc.api-docs.enabled")).isEqualTo("false")
            }
    }
}
