package vault.medialibrary

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.Configuration
import vault.medialibrary.identification.IdentificationPolicy
import vault.medialibrary.identification.configuration.IdentificationConfigurationValidator
import vault.medialibrary.tmdb.TmdbProperties

internal class IdentificationConfigurationTests {
    private val runner =
        ApplicationContextRunner()
            .withInitializer(ConfigDataApplicationContextInitializer())
            .withUserConfiguration(Settings::class.java, IdentificationConfigurationValidator::class.java)
            .withPropertyValues("spring.profiles.active=test", "app.tmdb.api-key=synthetic")

    @Test
    fun `identification prerequisites fail at startup rather than inside the provider factory`() {
        runner.run { context ->
            assertThat(context).hasNotFailed().hasSingleBean(IdentificationConfigurationValidator::class.java)
        }
        runner.withPropertyValues("spring.ai.model.chat=unknown").run { context ->
            assertThat(context).hasFailed()
            assertThat(
                context.startupFailure,
            ).hasRootCauseMessage("spring.ai.model.chat must be openai or google-genai")
        }
        runner.withPropertyValues("app.tmdb.api-key=").run { context ->
            assertThat(context).hasFailed()
            assertThat(
                context.startupFailure,
            ).hasRootCauseMessage("app.tmdb.api-key must be configured")
        }
        runner.withPropertyValues("app.identification.prompt-version=wrong-version").run { context ->
            assertThat(context).hasFailed()
            assertThat(context.startupFailure).hasRootCauseMessage(
                "app.identification.prompt-version must match entry-identification-v5",
            )
        }
        runner
            .withPropertyValues(
                "spring.ai.model.chat=google-genai",
                "app.gemini.request-timeout=2m",
            ).run { context ->
                assertThat(context).hasFailed()
                assertThat(context.startupFailure).hasRootCauseMessage(
                    "Gemini request-timeout (PT2M) must be below the identification heartbeat-timeout (PT2M)",
                )
            }
    }

    @Test
    fun `OpenAI validates its native timeout retries and key`() {
        val openai = runner.withPropertyValues(
            "spring.ai.model.chat=openai",
            "spring.ai.openai.api-key=synthetic",
        )
        openai.run { assertThat(it).hasNotFailed() }
        openai.withPropertyValues("app.identification.model=gemini-test").run {
            assertThat(it.startupFailure).hasRootCauseMessage(
                "A Gemini identification model cannot be used with the OpenAI provider",
            )
        }
        runner.withPropertyValues("spring.ai.model.chat=google-genai", "app.identification.model=gpt-test").run {
            assertThat(it.startupFailure).hasRootCauseMessage(
                "A GPT identification model cannot be used with the Gemini provider",
            )
        }
        openai.withPropertyValues("spring.ai.openai.api-key=").run {
            assertThat(it).hasFailed()
            assertThat(it.startupFailure).hasRootCauseMessage(
                "spring.ai.openai.api-key must be configured when spring.ai.model.chat=openai",
            )
        }
        for (property in listOf("spring.ai.openai.timeout=2m", "spring.ai.openai.responses.timeout=2m")) {
            openai.withPropertyValues(property).run {
                assertThat(it).hasFailed()
                assertThat(it.startupFailure).hasRootCauseMessage(
                    "OpenAI timeout (PT2M) must be positive and below the identification heartbeat-timeout (PT2M)",
                )
            }
        }
        for (property in listOf("spring.ai.openai.max-retries=1", "spring.ai.openai.responses.max-retries=1")) {
            openai.withPropertyValues(property).run {
                assertThat(it).hasFailed()
                assertThat(
                    it.startupFailure,
                ).hasRootCauseMessage("OpenAI max-retries must be zero; Temporal owns retries")
            }
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(IdentificationPolicy::class, TmdbProperties::class)
    class Settings
}
