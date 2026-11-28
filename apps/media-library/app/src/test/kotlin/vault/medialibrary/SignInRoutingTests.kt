package vault.medialibrary

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.web.util.UriComponentsBuilder
import java.net.URLDecoder
import java.nio.charset.StandardCharsets.UTF_8

internal class SignInRoutingTests : ApplicationIntegrationTest() {
    @Test
    fun `Google sign-in uses the frontend origin from forwarded headers`() {
        val response =
            Browser()
                .request(
                    get("/oauth2/authorization/google")
                        .header("X-Forwarded-Host", "127.0.0.1:3000")
                        .header("X-Forwarded-Proto", "http")
                        .header("X-Forwarded-Port", "3000"),
                ).response
        assertThat(response.status).isBetween(300, 399)
        val location = requireNotNull(response.getHeader("Location"))
        val callback = UriComponentsBuilder
            .fromUriString(location)
            .build()
            .queryParams
            .getFirst("redirect_uri")
        assertThat(URLDecoder.decode(requireNotNull(callback), UTF_8))
            .isEqualTo("http://127.0.0.1:3000/login/oauth2/code/google")
    }
}
