package vault.medialibrary.http

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

internal class RetryAfterHeaderTests {
    @Test
    fun `parseRetryAfterOrNull handles numeric seconds, RFC 1123 dates, and invalid headers`() {
        val clock = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC)
        assertThat(parseRetryAfterOrNull(" 12 ", clock)).isEqualTo(Duration.ofSeconds(12))
        assertThat(parseRetryAfterOrNull("Thu, 01 Jan 2026 00:00:30 GMT", clock)).isEqualTo(Duration.ofSeconds(30))
        assertThat(parseRetryAfterOrNull("Wed, 31 Dec 2025 23:59:00 GMT", clock)).isEqualTo(Duration.ZERO)
        for (invalid in listOf("not-a-date", "", "+2", "-0", "-1", "12.3", "1,2", "9223372036854775808")) {
            assertThat(parseRetryAfterOrNull(invalid, clock)).isNull()
        }
    }
}
