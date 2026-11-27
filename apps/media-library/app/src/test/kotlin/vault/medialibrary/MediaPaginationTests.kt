package vault.medialibrary

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.context.jdbc.Sql
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get

internal class MediaPaginationTests : ApplicationIntegrationTest() {
    @Test
    @Sql(scripts = ["/sql/media-pagination-fixture.sql"], executionPhase = Sql.ExecutionPhase.BEFORE_TEST_METHOD)
    fun `media and entry endpoints traverse all pages via opaque keyset cursors and reject mismatched cursors`() {
        val browser = Browser()
        browser.signIn("google-42")

        // TITLE sort: Alpha -> Bravo -> Charlie across 2 pages of limit=2.
        val titlePage1 =
            json.readTree(
                browser
                    .request(get("/api/media").param("sort", "TITLE").param("limit", "2"))
                    .response.contentAsString,
            )
        assertThat(titlePage1["items"].toList().map { it["title"].asString() }).containsExactly("Alpha", "Bravo")
        val titleCursor = titlePage1["nextCursor"].asString()
        assertThat(titleCursor).isNotBlank()

        // Using a TITLE cursor on a RECENT query is rejected with 400.
        assertThat(browser.request(get("/api/media").param("sort", "RECENT").param("cursor", titleCursor)))
            .hasStatus(400)

        val titlePage2 =
            json.readTree(
                browser
                    .request(get("/api/media").param("sort", "TITLE").param("limit", "2").param("cursor", titleCursor))
                    .response.contentAsString,
            )
        assertThat(titlePage2["items"].toList().map { it["title"].asString() }).containsExactly("Charlie")
        assertThat(titlePage2["nextCursor"].isNull).isTrue()

        // RECENT sort: Bravo (00:00:30Z) -> Alpha (00:00:20Z) -> Charlie (00:00:12Z).
        val recentPage1 =
            json.readTree(
                browser
                    .request(get("/api/media").param("sort", "RECENT").param("limit", "2"))
                    .response.contentAsString,
            )
        assertThat(recentPage1["items"].toList().map { it["title"].asString() }).containsExactly("Bravo", "Alpha")
        val recentCursor = recentPage1["nextCursor"].asString()
        val recentPage2 =
            json.readTree(
                browser
                    .request(
                        get("/api/media").param("sort", "RECENT").param("limit", "2").param("cursor", recentCursor),
                    ).response.contentAsString,
            )
        assertThat(recentPage2["items"].toList().map { it["title"].asString() }).containsExactly("Charlie")
        assertThat(recentPage2["nextCursor"].isNull).isTrue()

        // Linked entries for Charlie ordered by size DESC: 9000 -> 5000 -> 1000.
        val entriesPage1 =
            json.readTree(
                browser
                    .request(get("/api/media/0194b8a0-0000-7000-8000-000000000101/entries").param("limit", "2"))
                    .response.contentAsString,
            )
        assertThat(entriesPage1["items"].toList().map { it["name"].asString() })
            .containsExactly("Charlie Remux", "Charlie 4K")
        val entriesPage2 =
            json.readTree(
                browser
                    .request(
                        get("/api/media/0194b8a0-0000-7000-8000-000000000101/entries")
                            .param("limit", "2")
                            .param("cursor", entriesPage1["nextCursor"].asString()),
                    ).response.contentAsString,
            )
        assertThat(entriesPage2["items"].toList().map { it["name"].asString() }).containsExactly("Charlie 1080p")
        assertThat(entriesPage2["nextCursor"].isNull).isTrue()

        // Unlinked entries ordered by size DESC: 900 -> 500 -> 100.
        val unlinkedPage1 =
            json.readTree(
                browser
                    .request(get("/api/entries/unlinked").param("limit", "2"))
                    .response.contentAsString,
            )
        assertThat(unlinkedPage1["items"].toList().map { it["name"].asString() })
            .containsExactly("Unlinked Large", "Unlinked Medium")
        val unlinkedPage2 =
            json.readTree(
                browser
                    .request(
                        get("/api/entries/unlinked")
                            .param("limit", "2")
                            .param("cursor", unlinkedPage1["nextCursor"].asString()),
                    ).response.contentAsString,
            )
        assertThat(unlinkedPage2["items"].toList().map { it["name"].asString() }).containsExactly("Unlinked Small")
        assertThat(unlinkedPage2["nextCursor"].isNull).isTrue()
    }
}
