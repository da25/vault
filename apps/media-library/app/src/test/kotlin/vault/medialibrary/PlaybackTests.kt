package vault.medialibrary

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.jdbc.core.queryForObject
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import java.util.UUID

internal class PlaybackTests : ApplicationIntegrationTest() {
    @Test
    fun `single-video playback resolves a stream ticket and revokes on disconnect`() {
        val browser = Browser()
        val user = browser.signIn("google-42")
        assertThat(browser.connect(42)).hasStatus(200)
        val connId = connectionIdForUser(user.id, 42)
        val (_, entryId) = seedIdentifiedEntry(connId, "Main.Movie.2025")

        browser.csrf()
        val played =
            browser.request(
                post("/api/playbacks")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"entryId":"$entryId"}"""),
            )
        assertThat(played).withFailMessage(played.response.contentAsString).hasStatus(201)
        val playBody = json.readTree(played.response.contentAsString)
        val streamUrl = playBody["streamUrl"].asString()
        assertThat(playBody["expiresAt"].asString()).isNotBlank()

        // External media players fetch stream redirects without browser session cookies.
        for (method in listOf(get(streamUrl), head(streamUrl))) {
            val redirect = mvc.perform(method)
            assertThat(redirect).hasStatus(307)
            assertThat(redirect.response.getHeader("Location"))
                .isEqualTo("https://download.real-debrid.example/stream/Main.Movie.2025.mkv")
            assertThat(redirect.response.getHeader("Cache-Control")).contains("no-store")
            assertThat(redirect.response.getHeader("Referrer-Policy")).isEqualTo("no-referrer")
        }

        // Tampered tickets are rejected.
        assertThat(mvc.perform(get("/api/playback/streams/not-a-valid-ticket"))).hasStatus(410)

        // Disconnecting revokes previously issued tickets immediately.
        browser.csrf()
        assertThat(browser.request(delete("/api/connections/$connId"))).hasStatus(204)
        assertThat(mvc.perform(get(streamUrl))).hasStatus(410)
    }

    @Test
    fun `multi-video entry plays the largest video directly and enforces ownership`() {
        val owner = Browser()
        val ownerUser = owner.signIn("google-owner")
        assertThat(owner.connect(42)).hasStatus(200)
        val connId = connectionIdForUser(ownerUser.id, 42)
        val (_, entryId) = seedIdentifiedEntry(connId, "Multi Video Pack")
        provider.playbackMultiFile = true

        // Another user cannot play the owner's entry.
        val stranger = Browser()
        stranger.signIn("google-stranger")
        stranger.csrf()
        assertThat(
            stranger.request(
                post("/api/playbacks")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"entryId":"$entryId"}"""),
            ),
        ).hasStatus(404)

        // Playback selects the largest selected video file directly (Movie.Part1.mkv, 2 GB > 1.5 GB).
        owner.csrf()
        val largest =
            owner.request(
                post("/api/playbacks")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"entryId":"$entryId"}"""),
            )
        assertThat(largest).hasStatus(201)
        val largestStreamUrl = json.readTree(largest.response.contentAsString)["streamUrl"].asString()
        val largestRedirect = mvc.perform(get(largestStreamUrl))
        assertThat(largestRedirect).hasStatus(307)
        assertThat(largestRedirect.response.getHeader("Location"))
            .isEqualTo("https://download.real-debrid.example/stream/Movie.Part1.mkv")
    }

    private fun seedIdentifiedEntry(connectionId: UUID, name: String): Pair<UUID, UUID> {
        val mediaId =
            jdbc.queryForObject<UUID>(
                """
                INSERT INTO media (type, title, year)
                VALUES ('movie', 'Test Movie', 2025)
                RETURNING id
                """,
            )!!
        jdbc.update(
            "INSERT INTO media_external_id (media_id, source, external_id) VALUES (?, 'tmdb', '12345') ON CONFLICT DO NOTHING",
            mediaId,
        )
        val entryId =
            jdbc.queryForObject<UUID>(
                """
                INSERT INTO inventory_entry (account_id, source_id, name, hash, size_bytes, status, added_at)
                VALUES (?, 'torrent-1', ?, '0123456789012345678901234567890123456789', 4200000000, 'downloaded', CURRENT_TIMESTAMP)
                RETURNING id
                """,
                connectionId,
                name,
            )!!
        jdbc.update(
            """
            INSERT INTO entry_identification (entry_id, media_id, scan_epoch, model, prompt_version, evidence_summary)
            VALUES (?, ?, 1, 'test-model', 'v4', 'synthetic')
            """,
            entryId,
            mediaId,
        )
        return mediaId to entryId
    }
}
