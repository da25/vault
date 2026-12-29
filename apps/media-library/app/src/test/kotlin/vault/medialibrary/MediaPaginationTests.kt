package vault.medialibrary

import org.assertj.core.api.Assertions.assertThat
import org.jooq.DSLContext
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.jdbc.Sql
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get

internal class MediaPaginationTests : ApplicationIntegrationTest() {
    @Autowired
    private lateinit var dsl: DSLContext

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
        assertThat(titlePage1["items"][0].propertyNames())
            .containsExactlyInAnyOrder(
                "id",
                "type",
                "title",
                "backdropUrl",
                "logoUrl",
                "youtubeTrailerKey",
                "connectionIds",
                "watchStatus",
                "watched",
                "watchedAt",
                "releasedDate",
                "runtimeMinutes",
                "genres",
            )
        assertThat(entriesPage1["items"][0].propertyNames())
            .containsExactlyInAnyOrder("id", "connectionId", "name", "sizeBytes", "videoResolution")
    }

    @Test
    @Sql(scripts = ["/sql/media-pagination-fixture.sql"], executionPhase = Sql.ExecutionPhase.BEFORE_TEST_METHOD)
    fun `media endpoint filters watched and unwatched movies and exposes watchedAt`() {
        val browser = Browser()
        browser.signIn("google-42")
        val userId = java.util.UUID.fromString("0194b8a0-0000-7000-8000-000000000001")
        val simklAccountId = java.util.UUID.fromString("0194b8a0-0000-7000-8000-000000000901")
        val authGen = java.util.UUID.fromString("0194b8a0-0000-7000-8000-000000000902")
        val bravoMediaId = java.util.UUID.fromString("0194b8a0-0000-7000-8000-000000000103")
        val watchedAt = java.time.OffsetDateTime.parse("2025-05-01T18:30:00Z")
        dsl.execute(
            """
            INSERT INTO linked_account (id, user_id, provider, external_account_id, credentials, authorization_generation)
            VALUES (?, ?, 'simkl', 'simkl-42', E'\\x00', ?)
            """.trimIndent(),
            simklAccountId,
            userId,
            authGen,
        )
        dsl.execute(
            """
            INSERT INTO watch_status (account_id, media_id, status, watched_at)
            VALUES (?, ?, 'watched', CAST(? AS TIMESTAMPTZ))
            """.trimIndent(),
            simklAccountId,
            bravoMediaId,
            watchedAt.toString(),
        )

        val watchedOnly =
            json.readTree(
                browser
                    .request(get("/api/media").param("watched", "WATCHED").param("sort", "TITLE"))
                    .response.contentAsString,
            )
        assertThat(watchedOnly["items"].toList().map { it["title"].asString() }).containsExactly("Bravo")
        assertThat(watchedOnly["items"][0]["watched"].asBoolean()).isTrue()
        assertThat(java.time.OffsetDateTime.parse(watchedOnly["items"][0]["watchedAt"].asString()))
            .isEqualTo(watchedAt)

        val unwatchedOnly =
            json.readTree(
                browser
                    .request(get("/api/media").param("watched", "UNWATCHED").param("sort", "TITLE"))
                    .response.contentAsString,
            )
        assertThat(unwatchedOnly["items"].toList().map { it["title"].asString() }).containsExactly("Alpha", "Charlie")
        assertThat(unwatchedOnly["items"].toList().all { !it["watched"].asBoolean() }).isTrue()

        val bravoDetail =
            json.readTree(
                browser.request(get("/api/media/$bravoMediaId")).response.contentAsString,
            )
        assertThat(bravoDetail["watched"].asBoolean()).isTrue()
        assertThat(java.time.OffsetDateTime.parse(bravoDetail["watchedAt"].asString())).isEqualTo(watchedAt)
    }
}
