package vault.medialibrary.api

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.web.client.HttpClientErrorException
import org.springframework.web.client.HttpServerErrorException
import org.springframework.web.client.RestClientException
import vault.medialibrary.connection.ConnectionBusyException
import vault.medialibrary.integrations.simkl.SimklAuthorizationDeniedException
import vault.medialibrary.integrations.simkl.SimklDeviceSessionExpiredException
import vault.medialibrary.realdebrid.client.RealDebridException
import vault.medialibrary.simkl.SimklUpstreamException
import java.net.URI
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class ApiExceptionHandlerTests {
    private val clock = Clock.fixed(Instant.parse("2026-01-01T00:00:00.500Z"), ZoneOffset.UTC)
    private val handler = ApiExceptionHandler(clock)

    @Test
    fun `device denial and expiry are distinct terminal responses`() {
        val denied = handler.forbidden(SimklAuthorizationDeniedException())
        val expired = handler.gone(SimklDeviceSessionExpiredException())
        assertThat(denied.status).isEqualTo(403)
        assertThat(denied.type).isEqualTo(URI("urn:media-library:authorization-denied"))
        assertThat(expired.status).isEqualTo(410)
        assertThat(expired.type).isEqualTo(URI("urn:media-library:authorization-expired"))
    }

    @Test
    fun `both providers return safe gateway details and raw client messages stay private`() {
        for (error in listOf(RealDebridException("Unavailable"), SimklUpstreamException("Unavailable"))) {
            val problem = handler.providerFailure(error)
            assertThat(problem.status).isEqualTo(502)
            assertThat(problem.detail).isEqualTo("Unavailable")
        }
        assertThat(handler.providerFailure(RestClientException("private URL")).detail).doesNotContain("private")
    }

    @Test
    fun `only safe upstream retry hints reach the caller`() {
        val headers = HttpHeaders().apply {
            set(HttpHeaders.RETRY_AFTER, "Thu, 01 Jan 2026 00:00:12 GMT")
            set(HttpHeaders.SET_COOKIE, "private")
        }
        val limited = HttpClientErrorException.create(
            HttpStatus.TOO_MANY_REQUESTS,
            "private",
            headers,
            "private".toByteArray(),
            null,
        )
        val response = handler.providerResponse(limited)
        assertThat(response.statusCode.value()).isEqualTo(429)
        assertThat(response.body?.type).isEqualTo(URI("urn:media-library:provider-rate-limited"))
        assertThat(response.body?.detail).doesNotContain("private")
        assertThat(response.headers.getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("12")
        assertThat(response.headers.getFirst(HttpHeaders.SET_COOKIE)).isNull()
        headers.set(HttpHeaders.RETRY_AFTER, "invalid")
        val unavailable = HttpServerErrorException.create(
            HttpStatus.SERVICE_UNAVAILABLE,
            "private",
            headers,
            byteArrayOf(),
            null,
        )
        val failure = handler.providerResponse(unavailable)
        assertThat(failure.statusCode.value()).isEqualTo(502)
        assertThat(failure.headers.getFirst(HttpHeaders.RETRY_AFTER)).isNull()
    }

    @Test
    fun `busy account translates to conflict with problem type and retry delay`() {
        val response = handler.connectionBusy(ConnectionBusyException())
        assertThat(response.statusCode.value()).isEqualTo(409)
        assertThat(response.body?.type).isEqualTo(URI("urn:media-library:connection-busy"))
        assertThat(response.headers.getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("1")
    }
}
