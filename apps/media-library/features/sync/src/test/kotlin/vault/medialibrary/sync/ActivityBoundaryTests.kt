package vault.medialibrary.sync

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.temporal.activity.ActivityInterface
import io.temporal.client.ActivityCanceledException
import io.temporal.failure.ActivityFailure
import io.temporal.failure.ApplicationFailure
import io.temporal.failure.CanceledFailure
import io.temporal.testing.TestActivityExtension
import io.temporal.testing.TestEnvironmentOptions
import io.temporal.worker.WorkerFactoryOptions
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import org.springframework.dao.DataAccessResourceFailureException
import vault.medialibrary.sync.temporal.ActivityBoundaryInterceptor
import vault.medialibrary.sync.temporal.ActivityFailureTranslator
import java.time.Clock
import kotlin.test.assertFailsWith

internal class ActivityBoundaryTests {
    private val metrics = SimpleMeterRegistry()

    @JvmField
    @RegisterExtension
    val activities: TestActivityExtension =
        TestActivityExtension
            .newBuilder()
            .setTestEnvironmentOptions(
                TestEnvironmentOptions
                    .newBuilder()
                    .setWorkerFactoryOptions(
                        WorkerFactoryOptions
                            .newBuilder()
                            .setWorkerInterceptors(
                                ActivityBoundaryInterceptor(
                                    metrics,
                                    ActivityFailureTranslator(clock = Clock.systemUTC()),
                                ),
                            ).build(),
                    ).build(),
            ).setActivityImplementations(Probe())
            .build()

    @Test
    fun `native Activity interceptor preserves cancellation and emits bounded outcome metrics`(probe: ProbeOperations) {
        assertThat(probe.run("complete")).isEqualTo("done")
        val transient = assertFailsWith<ActivityFailure> { probe.run("fail") }.cause as ApplicationFailure
        assertThat(transient.isNonRetryable).isFalse()
        assertThat(transient.cause).isNull()
        assertThat(transient.message).doesNotContain("private")
        assertFailsWith<CanceledFailure> { probe.run("cancel") }
        for (outcome in listOf("completed", "failed", "cancelled")) {
            assertThat(
                metrics
                    .get("media.library.activity")
                    .tag("outcome", outcome)
                    .timer()
                    .count(),
            ).isEqualTo(1)
        }
        assertThat(
            metrics
                .get("media.library.activity.failures")
                .tag("category", "transient")
                .tag("retryable", "true")
                .counter()
                .count(),
        ).isEqualTo(1.0)
        assertThat(
            metrics.meters
                .flatMap { it.id.tags }
                .map { it.key }
                .distinct(),
        ).containsExactlyInAnyOrder("activity", "outcome", "category", "retryable")
    }

    @ActivityInterface
    interface ProbeOperations {
        fun run(outcome: String): String
    }

    class Probe : ProbeOperations {
        override fun run(outcome: String): String = when (outcome) {
            "fail" -> throw DataAccessResourceFailureException("private database body")
            "cancel" -> throw ActivityCanceledException()
            else -> "done"
        }
    }
}
