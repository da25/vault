package vault.medialibrary.integrations.realdebrid

import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import vault.medialibrary.connection.LinkedAccount
import vault.medialibrary.realdebrid.RealDebridAccess

class RealDebridSourceDetailsReaderTests {
    @Test
    fun `only names paths and sizes enter the source tool response`() {
        val mapper = JsonMapper.builder().build()
        val account = mockk<LinkedAccount>()
        val access = mockk<RealDebridAccess>()
        every { access.authorized<JsonNode>(account, any()) } returns mapper.readTree(
            """
            {"filename":"movie","original_filename":"original","links":["private"],
             "files":[{"path":"movie.mkv","bytes":17,"selected":1,"link":"private"}]}
            """,
        )
        val reader = RealDebridSourceDetailsReader(access, mockk())
        val result = mapper.writeValueAsString(reader.readDetails(account, "source"))
        assertThat(mapper.readTree(result)).isEqualTo(
            mapper
                .readTree(
                    """
                {"filename":"movie","original_filename":"original","files":[{"path":"movie.mkv","bytes":17}]}
                """,
                ),
        )
    }
}
