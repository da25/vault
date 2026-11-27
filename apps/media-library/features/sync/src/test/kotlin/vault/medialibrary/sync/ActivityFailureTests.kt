package vault.medialibrary.sync

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.ai.retry.NonTransientAiException
import org.springframework.ai.retry.TransientAiException
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.web.client.HttpClientErrorException
import java.time.Duration

internal class ActivityFailureTests {
    private val translator = ActivityFailureTranslator()

    @Test
    fun `transient AI and database failures retry without persisting private bodies`() {
        for (error in listOf(
            TransientAiException("private model body"),
            DataAccessResourceFailureException("private SQL"),
        )) {
            val failure = translator.translate(error)
            assertThat(failure.isNonRetryable).isFalse()
            assertThat(failure.cause).isNull()
            assertThat(failure.message).doesNotContain("private")
            assertThat(failure.details.size).isZero()
        }
        assertThat(translator.translate(NonTransientAiException("private token")).isNonRetryable).isTrue()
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
