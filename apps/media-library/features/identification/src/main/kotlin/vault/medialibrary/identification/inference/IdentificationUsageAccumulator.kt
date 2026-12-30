package vault.medialibrary.identification.inference

import com.google.genai.types.GenerateContentResponseUsageMetadata
import org.springframework.ai.chat.metadata.Usage
import org.springframework.ai.google.genai.metadata.GoogleGenAiUsage
import vault.medialibrary.identification.EntrySnapshot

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
