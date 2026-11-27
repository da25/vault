package vault.medialibrary

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.assertFailsWith

internal class DomainSupportTests {
    @Test
    fun `withLeaseCleanup preserves primary failure and attaches cleanup failure as suppressed`() {
        val primary = IllegalStateException("primary")
        val cleanup = RuntimeException("cleanup")
        val thrown =
            assertFailsWith<IllegalStateException> {
                withLeaseCleanup(release = { throw cleanup }) {
                    throw primary
                }
            }
        assertThat(thrown).isSameAs(primary)
        assertThat(thrown.suppressed).containsExactly(cleanup)
    }

    @Test
    fun `parseRetryAfter handles numeric seconds, RFC 1123 dates, and invalid headers`() {
        val clock = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC)
        assertThat(parseRetryAfter("12", clock)).isEqualTo(Duration.ofSeconds(12))
        assertThat(parseRetryAfter("Thu, 01 Jan 2026 00:00:30 GMT", clock)).isEqualTo(Duration.ofSeconds(30))
        assertThat(parseRetryAfter("Wed, 31 Dec 2025 23:59:00 GMT", clock)).isEqualTo(Duration.ZERO)
        assertThat(parseRetryAfter("not-a-date", clock)).isNull()
    }
}
