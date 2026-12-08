package vault.medialibrary

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse

internal class BuildMetadataConfigurationTests {
    @Test
    fun `normalizeBuildSha accepts dev and valid hex commits and rejects malformed values`() {
        assertThat(normalizeBuildSha("dev")).isEqualTo("dev")
        assertThat(normalizeBuildSha("a1b2c3d")).isEqualTo("a1b2c3d")
        assertThat(normalizeBuildSha("  0123456789abcdef0123456789abcdef01234567  "))
            .isEqualTo("0123456789abcdef0123456789abcdef01234567")
        assertThat(normalizeBuildSha("")).isEqualTo("dev")
        assertThat(normalizeBuildSha("not a sha\r\nX-Injected: 1")).isEqualTo("dev")
        assertThat(normalizeBuildSha("123456")).isEqualTo("dev")
    }

    @Test
    fun `buildHeaderFilter attaches X-Vault-Build header to every response`() {
        val registration = BuildMetadataConfiguration().buildHeaderFilter("c99367b123456789")
        val response = MockHttpServletResponse()
        registration.filter!!.doFilter(MockHttpServletRequest(), response, MockFilterChain())
        assertThat(response.getHeader("X-Vault-Build")).isEqualTo("c99367b123456789")
    }
}
