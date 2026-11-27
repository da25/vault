package vault.medialibrary.provider.realdebrid

import io.mockk.every
import io.mockk.mockk
import jakarta.validation.Validator
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.web.client.RestClient
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.time.Duration

internal class RealDebridSourceTests {
    private val api = mockk<RealDebridApi>()
    private val mapper = JsonMapper.builder().build()
    private val settings =
        RealDebridSettings(
            "synthetic-client",
            URI("https://unused.invalid/"),
            Duration.ofMillis(1),
            Duration.ofSeconds(5),
        )
    private val client =
        RealDebridClient(
            settings,
            RestClient.builder(),
            mockk<Validator>(),
            api,
            RealDebridRequestPacing(settings),
        )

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
            }.isInstanceOf(RealDebridFailure::class.java)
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
