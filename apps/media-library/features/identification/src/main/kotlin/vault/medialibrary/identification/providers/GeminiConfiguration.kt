package vault.medialibrary.identification.providers

import com.google.auth.oauth2.GoogleCredentials
import com.google.genai.Client
import com.google.genai.types.ClientOptions
import com.google.genai.types.HttpOptions
import com.google.genai.types.HttpRetryOptions
import okhttp3.OkHttpClient
import org.springframework.ai.model.google.genai.autoconfigure.chat.GoogleGenAiConnectionProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Lazy
import vault.medialibrary.identification.IdentificationPolicy

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(GoogleGenAiConnectionProperties::class, GeminiClientProperties::class)
class GeminiConfiguration {
    internal fun buildHttpOptions(
        connection: GoogleGenAiConnectionProperties,
        settings: GeminiClientProperties,
    ): HttpOptions {
        val builder =
            HttpOptions
                .builder()
                .timeout(settings.requestTimeout.toMillis().toInt())
                .retryOptions(HttpRetryOptions.builder().attempts(1).build())
        if (connection.isVertexAi) {
            if (settings.serviceTier == GeminiServiceTier.FLEX) {
                builder.headers(mapOf(VERTEX_SHARED_REQUEST_TYPE_HEADER to "flex"))
            }
        } else {
            builder.baseUrl(settings.baseUrl.toString())
        }
        return builder.build()
    }

    @Bean
    @Lazy
    fun googleGenAiClient(
        connection: GoogleGenAiConnectionProperties,
        settings: GeminiClientProperties,
        policy: IdentificationPolicy,
    ): Client {
        // Spring AI requests this bean only for the selected Google model; unused providers need no credentials.
        require(settings.requestTimeout < policy.heartbeatTimeout) {
            "Gemini request-timeout must be below the identification heartbeat-timeout"
        }
        val client =
            Client
                .builder()
                .clientOptions(
                    ClientOptions
                        .builder()
                        .customHttpClient(
                            OkHttpClient
                                .Builder()
                                .callTimeout(settings.requestTimeout)
                                .readTimeout(settings.requestTimeout)
                                .followRedirects(false)
                                .followSslRedirects(false)
                                .retryOnConnectionFailure(false)
                                .build(),
                        ).build(),
                )
        if (connection.isVertexAi) {
            require(!connection.projectId.isNullOrBlank()) {
                "spring.ai.google.genai.project-id must be configured for Vertex AI"
            }
            require(!connection.location.isNullOrBlank()) {
                "spring.ai.google.genai.location must be configured for Vertex AI"
            }
            client
                .vertexAI(true)
                .project(connection.projectId)
                .location(connection.location)
            connection.credentialsUri?.let { resource ->
                resource.inputStream.use { stream ->
                    client.credentials(GoogleCredentials.fromStream(stream))
                }
            }
        } else {
            require(!connection.apiKey.isNullOrBlank()) { "spring.ai.google.genai.api-key must be configured" }
            client
                .apiKey(connection.apiKey)
                .vertexAI(false)
        }
        return client.httpOptions(buildHttpOptions(connection, settings)).build()
    }

    internal companion object {
        const val VERTEX_SHARED_REQUEST_TYPE_HEADER = "X-Vertex-AI-LLM-Shared-Request-Type"
    }
}
