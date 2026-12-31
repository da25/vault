package vault.medialibrary.sync

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.web.client.HttpClientErrorException
import org.springframework.web.client.RestClientException
import vault.medialibrary.connection.ConnectionReauthorizationRequiredException
import vault.medialibrary.http.UpstreamServiceException
import vault.medialibrary.sync.temporal.ActivityFailureTranslator
import java.time.Clock
import java.time.Duration

internal class ActivityFailureTests {
    private val translator = ActivityFailureTranslator(clock = Clock.systemUTC())

    @Test
    fun `only explicitly transient provider exceptions retry and reconnect is terminal`() {
        val permanent = translator.translate(UpstreamServiceException("private"))
        val transient = translator.translate(UpstreamServiceException("private", retryable = true))
        val reconnect = translator.translateWithDiagnostics(ConnectionReauthorizationRequiredException())

        assertThat(permanent.isNonRetryable).isTrue()
        assertThat(transient.isNonRetryable).isFalse()
        assertThat(transient.message).doesNotContain("private")
        assertThat(reconnect.retryable).isFalse()
        assertThat(reconnect.category).isEqualTo("auth_failed")
    }

    @Test
    fun `transient HTTP and database failures retry without persisting private bodies`() {
        for (error in listOf(
            RestClientException("private HTTP body"),
            DataAccessResourceFailureException("private SQL"),
        )) {
            val failure = translator.translate(error)
            assertThat(failure.isNonRetryable).isFalse()
            assertThat(failure.cause).isNull()
            assertThat(failure.message).doesNotContain("private")
            assertThat(failure.details.size).isZero()
        }
    }

    @Test
    fun `provider rate limits preserve Retry-After while client errors do not retry`() {
        val headers = HttpHeaders().apply { set("Retry-After", "12") }
        val limited =
            HttpClientErrorException.create(
                HttpStatus.TOO_MANY_REQUESTS,
                "private",
                headers,
                byteArrayOf(),
                null,
            )
        val failure = translator.translate(limited)
        assertThat(failure.isNonRetryable).isFalse()
        assertThat(failure.nextRetryDelay).isEqualTo(Duration.ofSeconds(12))
        val denied = HttpClientErrorException(HttpStatus.UNAUTHORIZED, "private token")
        assertThat(translator.translate(denied).isNonRetryable).isTrue()
        assertThat(translator.translate(IllegalArgumentException("private entry")).isNonRetryable).isTrue()
    }
}
