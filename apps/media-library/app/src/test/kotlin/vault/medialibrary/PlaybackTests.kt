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
    fun `entry sizes and single-video playback resolve playlist and stream tickets and revoke on disconnect`() {
        val browser = Browser()
        val user = browser.signIn("google-42")
        assertThat(browser.connect(42)).hasStatus(200)
        val connId = connectionIdForUser(user.id, 42)
        val (mediaId, entryId) = seedIdentifiedEntry(connId, "Test\n#EXTINF:0,Injected")

        val sizes = browser.request(get("/api/media/$mediaId/entry-sizes"))
        assertThat(sizes).hasStatus(200)
        val sizeNodes = json.readTree(sizes.response.contentAsString)
        assertThat(sizeNodes.size()).isEqualTo(1)
        assertThat(sizeNodes[0]["entryId"].asString()).isEqualTo(entryId.toString())
        assertThat(sizeNodes[0]["bytes"].asLong()).isEqualTo(4_200_000_000L)

        browser.csrf()
        val played =
            browser.request(
                post("/api/playback")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"entryId":"$entryId"}"""),
            )
        assertThat(played).withFailMessage(played.response.contentAsString).hasStatus(200)
        val playBody = json.readTree(played.response.contentAsString)
        assertThat(playBody["status"].asString()).isEqualTo("ready")
        val playlistUrl = playBody["playlistUrl"].asString()
        val streamUrl = playBody["streamUrl"].asString()

        // External media players fetch playlists and streams without browser session cookies.
        val playlist = mvc.perform(get(playlistUrl))
        assertThat(playlist).hasStatus(200)
        assertThat(playlist.response.getHeader("Cache-Control")).contains("no-store")
        assertThat(playlist.response.getHeader("Referrer-Policy")).isEqualTo("no-referrer")
        val lines = playlist.response.contentAsString
            .trim()
            .lines()
        assertThat(lines).hasSize(3)
        assertThat(lines[0]).isEqualTo("#EXTM3U")
        assertThat(lines[1]).isEqualTo("#EXTINF:-1,Test #EXTINF:0,Injected")
        assertThat(lines[2]).contains("/api/playback/streams/")

        for (method in listOf(get(streamUrl), head(streamUrl))) {
            val redirect = mvc.perform(method)
            assertThat(redirect).hasStatus(307)
            assertThat(redirect.response.getHeader("Location"))
                .isEqualTo("https://download.real-debrid.example/stream/Main.Movie.2025.mkv")
            assertThat(redirect.response.getHeader("Cache-Control")).contains("no-store")
        }

        // Tampered tickets are rejected.
        assertThat(mvc.perform(get("/api/playback/streams/not-a-valid-ticket"))).hasStatus(410)

        // Disconnecting revokes previously issued tickets immediately.
        browser.csrf()
        assertThat(browser.request(delete("/api/connections/$connId"))).hasStatus(204)
        assertThat(mvc.perform(get(playlistUrl))).hasStatus(410)
        assertThat(mvc.perform(get(streamUrl))).hasStatus(410)
    }

    @Test
    fun `multi-video entry returns file choices and resolves the chosen file while enforcing ownership`() {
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
                post("/api/playback")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"entryId":"$entryId"}"""),
            ),
        ).hasStatus(404)

        owner.csrf()
        val choices =
            owner.request(
                post("/api/playback")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"entryId":"$entryId"}"""),
            )
        assertThat(choices).hasStatus(200)
        val choiceBody = json.readTree(choices.response.contentAsString)
        assertThat(choiceBody["status"].asString()).isEqualTo("choose_file")
        assertThat(choiceBody["files"].size()).isEqualTo(2)
        assertThat(choiceBody["files"][1]["id"].asInt()).isEqualTo(2)

        val resolved =
            owner.request(
                post("/api/playback")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"entryId":"$entryId","fileId":2}"""),
            )
        assertThat(resolved).hasStatus(200)
        val streamUrl = json.readTree(resolved.response.contentAsString)["streamUrl"].asString()
        val redirect = mvc.perform(get(streamUrl))
        assertThat(redirect).hasStatus(307)
        assertThat(redirect.response.getHeader("Location"))
            .isEqualTo("https://download.real-debrid.example/stream/Movie.Part2.mkv")
    }

    private fun seedIdentifiedEntry(connectionId: UUID, name: String): Pair<UUID, UUID> {
        val mediaId =
            jdbc.queryForObject<UUID>(
                """
                INSERT INTO media (type, tmdb_id, title, year)
                VALUES ('movie', 12345, 'Test Movie', 2025)
                ON CONFLICT (type, tmdb_id) DO UPDATE SET title = EXCLUDED.title
                RETURNING id
                """,
            )!!
        val entryId =
            jdbc.queryForObject<UUID>(
                """
                INSERT INTO debrid_entry (connection_id, source_id, name, hash, size_bytes, status, added_at)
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
