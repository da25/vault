package vault.medialibrary.identification.inference

import com.google.genai.types.GenerateContentResponseUsageMetadata
import com.google.genai.types.TrafficType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.ai.chat.metadata.DefaultUsage
import org.springframework.ai.google.genai.metadata.GoogleGenAiUsage
import vault.medialibrary.identification.EntrySnapshot
import vault.medialibrary.identification.IDENTIFICATION_PROMPT_VERSION
import vault.medialibrary.identification.IdentificationPolicy
import vault.medialibrary.identification.testEntrySnapshot
import java.time.Duration

internal class IdentificationUsageAccumulatorTests {
    @Test
    fun `aggregates multi-turn Gemini usage and preserves raw ON_DEMAND_FLEX trafficType`() {
        val turn1 =
            GoogleGenAiUsage.from(
                GenerateContentResponseUsageMetadata
                    .builder()
                    .promptTokenCount(1_200)
                    .candidatesTokenCount(45)
                    .thoughtsTokenCount(80)
                    .cachedContentTokenCount(0)
                    .totalTokenCount(1_325)
                    .trafficType(TrafficType("ON_DEMAND_FLEX"))
                    .build(),
            )
        val turn2 =
            GoogleGenAiUsage.from(
                GenerateContentResponseUsageMetadata
                    .builder()
                    .promptTokenCount(1_650)
                    .candidatesTokenCount(60)
                    .thoughtsTokenCount(40)
                    .cachedContentTokenCount(900)
                    .totalTokenCount(1_750)
                    .trafficType(TrafficType("ON_DEMAND_FLEX"))
                    .build(),
            )

        val accumulator = IdentificationUsageAccumulator()
        accumulator.record(turn1)
        accumulator.record(turn2)

        val payload = accumulator.toLogPayload(snapshot())
        assertThat(payload["turns"]).isEqualTo(2)
        assertThat(payload["model"]).isEqualTo("gemini-3.8-flash")
        assertThat(payload["promptTokens"]).isEqualTo(2_850L)
        assertThat(payload["completionTokens"]).isEqualTo(105L)
        assertThat(payload["thoughtsTokens"]).isEqualTo(120L)
        assertThat(payload["cachedTokens"]).isEqualTo(900L)
        assertThat(payload["trafficTypes"]).isEqualTo("ON_DEMAND_FLEX")
    }

    @Test
    fun `logs provider-agnostic usage cleanly when native Gemini metadata is absent`() {
        val accumulator = IdentificationUsageAccumulator()
        accumulator.record(DefaultUsage(500, 30, 530))

        val payload = accumulator.toLogPayload(snapshot())
        assertThat(payload["turns"]).isEqualTo(1)
        assertThat(payload["promptTokens"]).isEqualTo(500L)
        assertThat(payload["completionTokens"]).isEqualTo(30L)
        assertThat(payload).doesNotContainKeys("thoughtsTokens", "cachedTokens", "trafficTypes")
    }

    private fun snapshot(): EntrySnapshot = testEntrySnapshot(
        policy =
        IdentificationPolicy(
            model = "gemini-3.8-flash",
            promptVersion = IDENTIFICATION_PROMPT_VERSION,
            batchSize = 100,
            concurrency = 4,
            toolCallLimit = 16,
            attemptTimeout = Duration.ofMinutes(10),
            totalTimeout = Duration.ofMinutes(30),
            heartbeatTimeout = Duration.ofMinutes(4),
            maxAttempts = 3,
        ),
        hash = "hash",
        sizeBytes = 12,
    )
}
