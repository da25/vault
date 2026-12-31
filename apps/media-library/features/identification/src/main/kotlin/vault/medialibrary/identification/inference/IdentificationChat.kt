package vault.medialibrary.identification.inference

import io.github.oshai.kotlinlogging.KotlinLogging
import io.micrometer.observation.ObservationRegistry
import org.springframework.ai.chat.client.ChatClient
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor
import org.springframework.ai.model.tool.DefaultToolCallingManager
import org.springframework.ai.model.tool.ToolCallLimitExceededException
import org.springframework.core.io.ClassPathResource
import org.springframework.stereotype.Component
import tools.jackson.databind.json.JsonMapper
import vault.medialibrary.identification.EntrySnapshot
import vault.medialibrary.identification.Identification
import vault.medialibrary.identification.IdentificationRejectedException
import vault.medialibrary.identification.providers.ModelResponseValidator
import vault.medialibrary.identification.providers.PortableModelResponseValidator
import java.time.Clock

private val logger = KotlinLogging.logger {}

/** Spring-managed client configuration is shared; each invocation's tools, limits and conversation are isolated. */
@Component
class IdentificationChat(
    private val clients: ChatClient.Builder,
    private val advisors: ToolCallingAdvisor.Builder<*>,
    private val observations: ObservationRegistry,
    private val mapper: JsonMapper,
    private val validators: List<ModelResponseValidator> = listOf(PortableModelResponseValidator()),
    private val clock: Clock,
) {
    private val prompt = ClassPathResource("identification/system-prompt.txt").getContentAsString(Charsets.UTF_8)

    fun run(entry: EntrySnapshot, tools: IdentificationTools) {
        val usage = IdentificationUsageAccumulator()
        val manager =
            DefaultToolCallingManager
                .builder()
                .observationRegistry(observations)
                .maxTotalToolCalls(entry.command.policy.toolCallLimit)
                .build()
        val advisor =
            advisors
                .copy()
                .toolCallingManager(manager)
                .toolExecutionEligibilityChecker { response ->
                    usage.record(response.metadata.usage)
                    validators.forEach { it.validate(response) }
                    response.hasToolCalls()
                }.build()
        val response =
            try {
                clients
                    .clone()
                    .defaultAdvisors(advisor)
                    .build()
                    .prompt()
                    .system(prompt)
                    .user(
                        mapper.writeValueAsString(
                            mapOf(
                                "entry_name" to entry.name,
                                "size_bytes" to entry.sizeBytes,
                                "current_time_utc" to clock.instant().toString(),
                                "prompt_version" to entry.command.policy.promptVersion,
                            ),
                        ),
                    ).tools(tools.callbacks())
                    .call()
                    .chatResponse()
            } finally {
                if (usage.turns > 0) {
                    logger.atInfo {
                        message = "Identification LLM usage"
                        payload = usage.toLogPayload(entry)
                    }
                }
            }
        if (response
                ?.result
                ?.metadata
                ?.finishReason == ToolCallLimitExceededException.FINISH_REASON
        ) {
            throw IdentificationRejectedException("Model exceeded the tool-call limit")
        }
    }
}
