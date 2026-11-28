package vault.medialibrary

import io.micrometer.observation.Observation
import io.micrometer.observation.ObservationRegistry
import io.micrometer.tracing.Tracer
import io.opentelemetry.sdk.trace.export.SpanExporter
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.slf4j.MDC
import org.springframework.beans.factory.getBean
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.micrometer.observation.autoconfigure.ObservationAutoConfiguration
import org.springframework.boot.micrometer.tracing.autoconfigure.MicrometerTracingAutoConfiguration
import org.springframework.boot.micrometer.tracing.opentelemetry.autoconfigure.OpenTelemetryTracingAutoConfiguration
import org.springframework.boot.micrometer.tracing.opentelemetry.autoconfigure.otlp.OtlpTracingAutoConfiguration
import org.springframework.boot.opentelemetry.autoconfigure.OpenTelemetrySdkAutoConfiguration
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer
import org.springframework.boot.test.context.runner.ApplicationContextRunner

internal class ObservabilityConfigurationTests {
    @Test
    fun `observations create correlated spans without a trace exporter by default`() {
        ApplicationContextRunner()
            .withInitializer(ConfigDataApplicationContextInitializer())
            .withPropertyValues(
                "spring.config.location=classpath:application.yaml",
                "spring.profiles.active=test",
            ).withConfiguration(
                AutoConfigurations.of(
                    ObservationAutoConfiguration::class.java,
                    MicrometerTracingAutoConfiguration::class.java,
                    OpenTelemetrySdkAutoConfiguration::class.java,
                    OpenTelemetryTracingAutoConfiguration::class.java,
                    OtlpTracingAutoConfiguration::class.java,
                ),
            ).run { context ->
                assertThat(context).hasNotFailed().hasSingleBean(Tracer::class.java)
                assertThat(context).doesNotHaveBean(SpanExporter::class.java)
                val tracer = context.getBean<Tracer>()
                val observations = context.getBean<ObservationRegistry>()
                Observation.createNotStarted("vault.configuration.check", observations).observe {
                    val span = requireNotNull(tracer.currentSpan())
                    assertThat(span.context().traceId()).matches("[0-9a-f]{32}")
                    assertThat(span.context().traceId()).isNotEqualTo("0".repeat(32))
                    assertThat(MDC.get("traceId")).isEqualTo(span.context().traceId())
                    assertThat(MDC.get("spanId")).isEqualTo(span.context().spanId())
                }
                assertThat(tracer.currentSpan()).isNull()
            }
    }
}
