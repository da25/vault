package vault.medialibrary.identification

import com.google.genai.types.GenerateContentResponseUsageMetadata
import io.github.oshai.kotlinlogging.KotlinLogging
import io.micrometer.observation.ObservationRegistry
import org.springframework.ai.chat.client.ChatClient
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor
import org.springframework.ai.chat.metadata.Usage
import org.springframework.ai.google.genai.metadata.GoogleGenAiUsage
import org.springframework.ai.model.tool.DefaultToolCallingManager
import org.springframework.ai.model.tool.ToolCallLimitExceededException
import org.springframework.core.io.ClassPathResource
import org.springframework.stereotype.Component
import tools.jackson.databind.json.JsonMapper
import java.time.Clock

private val logger = KotlinLogging.logger {}

internal class IdentificationUsageAccumulator {
    var turns: Int = 0
        private set
    var promptTokens: Long = 0
        private set
    var completionTokens: Long = 0
        private set
    var thoughtsTokens: Long = 0
        private set
    var cachedTokens: Long = 0
        private set
    private val trafficTypes = linkedSetOf<String>()

    fun record(usage: Usage?) {
        turns++
        if (usage == null) {
            return
        }
        promptTokens += usage.promptTokens.toLong()
        completionTokens += usage.completionTokens.toLong()
        val nativeUsage = usage.nativeUsage
        if (nativeUsage is GenerateContentResponseUsageMetadata) {
            nativeUsage.thoughtsTokenCount().ifPresent { thoughtsTokens += it.toLong() }
            nativeUsage.cachedContentTokenCount().ifPresent { cachedTokens += it.toLong() }
            nativeUsage.trafficType().ifPresent { trafficType ->
                val raw = trafficType.toString().trim()
                if (raw.isNotEmpty()) {
                    trafficTypes.add(raw)
                }
            }
        } else if (usage is GoogleGenAiUsage) {
            usage.thoughtsTokenCount?.let { thoughtsTokens += it.toLong() }
            usage.cachedContentTokenCount?.let { cachedTokens += it.toLong() }
            usage.trafficType?.let { trafficTypes.add(it.value) }
        }
    }

    fun toLogPayload(entry: EntrySnapshot): Map<String, Any> = buildMap {
        put("entryId", entry.command.entryId.toString())
        put("model", entry.command.policy.model)
        put("turns", turns)
        put("promptTokens", promptTokens)
        put("completionTokens", completionTokens)
        if (thoughtsTokens > 0) {
            put("thoughtsTokens", thoughtsTokens)
        }
        if (cachedTokens > 0) {
            put("cachedTokens", cachedTokens)
        }
        if (trafficTypes.isNotEmpty()) {
            put("trafficTypes", trafficTypes.joinToString(","))
        }
    }
}

/** Spring-managed client configuration is shared; each invocation's tools, limits and conversation are isolated. */
@Component
class IdentificationChat(
    private val clients: ChatClient.Builder,
    private val advisors: ToolCallingAdvisor.Builder<*>,
    private val observations: ObservationRegistry,
    private val mapper: JsonMapper,
    private val validators: List<ModelResponseValidator> = listOf(PortableModelResponseValidator()),
    private val clock: Clock = Clock.systemUTC(),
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
            throw IdentificationRejected("Model exceeded the tool-call limit")
        }
    }
}
