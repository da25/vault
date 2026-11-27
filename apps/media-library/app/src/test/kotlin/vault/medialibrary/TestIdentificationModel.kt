package vault.medialibrary

import org.springframework.ai.chat.messages.AssistantMessage
import org.springframework.ai.chat.model.ChatModel
import org.springframework.ai.chat.model.ChatResponse
import org.springframework.ai.chat.model.Generation
import org.springframework.ai.chat.prompt.Prompt
import org.springframework.ai.model.tool.ToolCallingChatOptions
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary

/** Required AI dependency for integration tests; never contacts a real model or invents an association. */
@TestConfiguration(proxyBeanMethods = false)
internal class TestIdentificationModel {
    @Bean
    @Primary
    fun identificationModel(): ChatModel = object : ChatModel {
        override fun getOptions() = ToolCallingChatOptions.builder().build()

        override fun call(prompt: Prompt): ChatResponse {
            val call =
                AssistantMessage.ToolCall(
                    "synthetic-decision",
                    "function",
                    "report_unresolved",
                    """{"reason":"Synthetic integration model supplies no canonical identity"}""",
                )
            val message =
                AssistantMessage
                    .builder()
                    .content("")
                    .toolCalls(listOf(call))
                    .build()
            return ChatResponse(listOf(Generation(message)))
        }
    }
}
