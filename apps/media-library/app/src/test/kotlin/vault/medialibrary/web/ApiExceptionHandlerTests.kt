package vault.medialibrary.web

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders
import vault.medialibrary.connection.ConnectionBusy
import java.net.URI

class ApiExceptionHandlerTests {
    @Test
    fun `missing failure messages have a safe public fallback`() {
        val response = ApiExceptionHandler().providerFailure(Exception())
        assertThat(response.statusCode.value()).isEqualTo(502)
        assertThat(response.body?.detail).isEqualTo("Request could not be completed")
    }

    @Test
    fun `domain exceptions carry their own status, problem type, and Retry-After header`() {
        val response = ApiExceptionHandler().domainFailure(ConnectionBusy())
        assertThat(response.statusCode.value()).isEqualTo(409)
        assertThat(response.body?.type).isEqualTo(URI("urn:media-library:connection-busy"))
        assertThat(response.headers.getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("1")
    }
}
