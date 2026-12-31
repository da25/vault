package vault.medialibrary

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.ai.chat.model.ChatModel
import org.springframework.ai.google.genai.GoogleGenAiChatModel
import org.springframework.ai.model.google.genai.autoconfigure.chat.GoogleGenAiChatAutoConfiguration
import org.springframework.ai.model.openai.autoconfigure.OpenAiChatAutoConfiguration
import org.springframework.ai.model.openai.autoconfigure.OpenAiResponsesChatAutoConfiguration
import org.springframework.ai.model.tool.DefaultToolCallingManager
import org.springframework.ai.model.tool.ToolCallingManager
import org.springframework.ai.openai.OpenAiChatModel
import org.springframework.ai.openai.responses.OpenAiResponsesChatModel
import org.springframework.ai.retry.NonTransientAiException
import org.springframework.ai.retry.TransientAiException
import org.springframework.ai.retry.autoconfigure.SpringAiRetryAutoConfiguration
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import vault.medialibrary.failure.FailureClassification
import vault.medialibrary.failure.FailureClassifier
import vault.medialibrary.identification.IdentificationPolicy
import vault.medialibrary.identification.providers.GeminiConfiguration
import vault.medialibrary.identification.providers.GeminiFailureClassifier
import vault.medialibrary.identification.providers.OpenAiFailureClassifier
import vault.medialibrary.identification.providers.OpenAiModelResponseValidator
import vault.medialibrary.identification.providers.PortableModelResponseValidator
import vault.medialibrary.identification.providers.SpringAiFailureClassifier
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock

internal class ChatProviderConfigurationTests {
    private val runner =
        ApplicationContextRunner()
            .withInitializer(ConfigDataApplicationContextInitializer())
            .withConfiguration(
                AutoConfigurations.of(
                    SpringAiRetryAutoConfiguration::class.java,
                    OpenAiChatAutoConfiguration::class.java,
                    OpenAiResponsesChatAutoConfiguration::class.java,
                    GoogleGenAiChatAutoConfiguration::class.java,
                ),
            ).withUserConfiguration(
                Tools::class.java,
                OpenAiFailureClassifier::class.java,
                GeminiFailureClassifier::class.java,
                SpringAiFailureClassifier::class.java,
                GeminiConfiguration::class.java,
                PortableModelResponseValidator::class.java,
                OpenAiModelResponseValidator::class.java,
            ).withPropertyValues("spring.profiles.active=test")

    @Test
    fun `provider classification precedes the generic Spring AI retry rule`() {
        for (provider in listOf("openai", "google-genai")) {
            runner
                .withPropertyValues(
                    "spring.ai.model.chat=$provider",
                    "spring.ai.openai.api-key=synthetic",
                    "spring.ai.google.genai.api-key=synthetic",
                ).run { context ->
                    val classifiers = context.getBeanProvider(FailureClassifier::class.java).orderedStream().toList()
                    assertThat(classifiers).hasSize(2)
                    assertThat(classifiers.last()).isInstanceOf(SpringAiFailureClassifier::class.java)
                    fun classify(error: Throwable) = classifiers.firstNotNullOfOrNull {
                        it.classify(error, Clock.systemUTC())
                    }
                    assertThat(classify(TransientAiException("private")))
                        .isEqualTo(FailureClassification.Retryable("TransientAiException"))
                    assertThat(classify(NonTransientAiException("private"))).isNull()
                }
        }
    }

    @Test
    fun `selecting OpenAI creates exactly one Responses model and registers OpenAI response validator`() {
        runner
            .withPropertyValues(
                "spring.ai.model.chat=openai",
                "spring.ai.openai.api-key=synthetic-test-key",
                "app.identification.model=gpt-6-luna",
            ).run { context ->
                assertThat(context)
                    .hasNotFailed()
                    .hasSingleBean(ChatModel::class.java)
                    .hasSingleBean(OpenAiResponsesChatModel::class.java)
                    .hasSingleBean(PortableModelResponseValidator::class.java)
                    .hasSingleBean(OpenAiModelResponseValidator::class.java)
                    .doesNotHaveBean(OpenAiChatModel::class.java)
                    .doesNotHaveBean(GoogleGenAiChatModel::class.java)
            }
    }

    @Test
    fun `selecting Gemini creates exactly one model without OpenAI credentials or OpenAI validator`() {
        runner
            .withPropertyValues(
                "spring.ai.model.chat=google-genai",
                "spring.ai.google.genai.api-key=synthetic-google-key",
                "spring.ai.openai.api-key=",
                "app.identification.model=synthetic-gemini-model",
            ).run { context ->
                assertThat(context)
                    .hasNotFailed()
                    .hasSingleBean(ChatModel::class.java)
                    .hasSingleBean(GoogleGenAiChatModel::class.java)
                    .hasSingleBean(PortableModelResponseValidator::class.java)
                    .doesNotHaveBean(OpenAiModelResponseValidator::class.java)
                    .doesNotHaveBean(OpenAiChatModel::class.java)
                    .doesNotHaveBean(OpenAiResponsesChatModel::class.java)
            }
    }

    @Test
    fun `Gemini requires its key and a timeout below the heartbeat only when selected`() {
        val gemini = runner.withPropertyValues(
            "spring.ai.model.chat=google-genai",
            "spring.ai.google.genai.api-key=synthetic-google-key",
            "app.identification.model=synthetic-gemini-model",
        )
        gemini.withPropertyValues("spring.ai.google.genai.api-key=").run {
            assertThat(it).hasFailed()
            assertThat(it.startupFailure).hasRootCauseMessage("spring.ai.google.genai.api-key must be configured")
        }
        gemini.withPropertyValues("app.gemini.request-timeout=2m").run {
            assertThat(it).hasFailed()
            assertThat(it.startupFailure).hasRootCauseMessage(
                "Gemini request-timeout must be below the identification heartbeat-timeout",
            )
        }
    }

    @Test
    fun `Vertex AI mode validates project and location and requires no Developer API key`(
        @TempDir
        tempDir: Path,
    ) {
        val syntheticCredentials = tempDir.resolve("synthetic-adc.json")
        Files.writeString(
            syntheticCredentials,
            """{"type":"authorized_user","client_id":"synthetic","client_secret":"synthetic","refresh_token":"synthetic"}""",
        )
        val vertex = runner.withPropertyValues(
            "spring.ai.model.chat=google-genai",
            "spring.ai.google.genai.vertex-ai=true",
            "spring.ai.google.genai.api-key=",
            "app.identification.model=gemini-4-hydrogen",
        )
        vertex.run {
            assertThat(it).hasFailed()
            assertThat(it.startupFailure).hasRootCauseMessage(
                "spring.ai.google.genai.project-id must be configured for Vertex AI",
            )
        }
        vertex.withPropertyValues("spring.ai.google.genai.project-id=synthetic-project").run {
            assertThat(it).hasFailed()
            assertThat(it.startupFailure).hasRootCauseMessage(
                "spring.ai.google.genai.location must be configured for Vertex AI",
            )
        }
        vertex
            .withPropertyValues(
                "spring.ai.google.genai.project-id=synthetic-project",
                "spring.ai.google.genai.location=global",
                "spring.ai.google.genai.credentials-uri=${syntheticCredentials.toUri()}",
            ).run { context ->
                assertThat(context)
                    .hasNotFailed()
                    .hasSingleBean(ChatModel::class.java)
                    .hasSingleBean(GoogleGenAiChatModel::class.java)
            }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(IdentificationPolicy::class)
    class Tools {
        @Bean
        fun toolCallingManager(): ToolCallingManager = DefaultToolCallingManager.builder().build()
    }
}
