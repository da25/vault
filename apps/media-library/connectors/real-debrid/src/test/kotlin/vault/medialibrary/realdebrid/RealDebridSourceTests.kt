package vault.medialibrary.realdebrid

import io.mockk.every
import io.mockk.mockk
import jakarta.validation.Validator
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatusCode
import org.springframework.web.client.RestClientResponseException
import tools.jackson.databind.json.JsonMapper
import vault.medialibrary.realdebrid.client.RealDebridApi
import vault.medialibrary.realdebrid.client.RealDebridClient
import vault.medialibrary.realdebrid.client.RealDebridException

internal class RealDebridSourceTests {
    private val api = mockk<RealDebridApi>()
    private val mapper = JsonMapper.builder().build()
    private val client = RealDebridClient(mockk<Validator>(), api)

    @Test
    fun `legal and bandwidth refusals do not trigger credential refresh or retries`() {
        for (status in listOf(451, 509)) {
            every { api.torrentInfo(any(), any()) } throws
                RestClientResponseException("refused", HttpStatusCode.valueOf(status), "refused", null, null, null)
            assertThatThrownBy { client.torrentInfo("synthetic-token", "source") }
                .isExactlyInstanceOf(RealDebridException::class.java)
                .hasFieldOrPropertyWithValue("retryable", false)
        }
    }

    @Test
    fun `malformed or mismatched source details cannot become identification evidence`() {
        for (body in listOf(
            "[]",
            "{}",
            """{"id":"other","filename":"Title","files":[]}""",
            """{"id":"source","filename":42,"files":[]}""",
            """{"id":"source","filename":"Title","files":[{"path":"/x","bytes":"42"}]}""",
        )) {
            every { api.torrentInfo("Bearer synthetic-token", "source") } returns mapper.readTree(body)
            assertThatThrownBy {
                client.torrentInfo("synthetic-token", "source")
            }.isInstanceOf(RealDebridException::class.java)
        }
    }

    @Test
    fun `valid source details preserve Unicode paths sizes and unknown fields`() {
        val body =
            mapper.readTree(
                """{"id":"source","filename":"原始 + {name}","files":[{"path":"/原始/file","bytes":42}],"extra":true}""",
            )
        every { api.torrentInfo("Bearer synthetic-token", "source") } returns body
        assertThat(client.torrentInfo("synthetic-token", "source")).isSameAs(body)
    }
}
