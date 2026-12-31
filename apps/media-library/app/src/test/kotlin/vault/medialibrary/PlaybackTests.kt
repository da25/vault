package vault.medialibrary

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.jdbc.core.queryForObject
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import vault.medialibrary.connection.AuthorizedAccount
import vault.medialibrary.connection.LinkedAccountId
import vault.medialibrary.connection.OwnerId
import vault.medialibrary.playback.PlaybackProperties
import vault.medialibrary.playback.PlaybackUnavailableException
import vault.medialibrary.playback.selection.VideoSelection
import vault.medialibrary.playback.ticket.InvalidPlaybackTicketException
import vault.medialibrary.playback.ticket.PlaybackTickets
import java.net.URI
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

internal class PlaybackTests : ApplicationIntegrationTest() {
    @Autowired
    lateinit var playbackSettings: PlaybackProperties

    private val owner = Browser()

    private fun copy(): UUID {
        owner.apply {
            assertThat(login()).hasStatus(200)
            csrf()
        }
        return seedCopy(connectionId())
    }

    private fun Browser.play(id: UUID) = request(
        post("/api/playbacks").contentType(MediaType.APPLICATION_JSON).content("""{"copyId":"$id"}"""),
    )

    private fun issue(id: UUID): String {
        val result = owner.play(id)
        assertThat(result).hasStatus(201)
        assertThat(result.response.getHeader("Cache-Control")).contains("no-store")
        val body = json.readTree(result.response.contentAsString)
        assertThat(body["expiresAt"].asString()).isNotBlank()
        return body["streamUrl"].asString()
    }

    @Test
    fun `players may probe and reuse links without a session until disconnect`() {
        val id = copy()
        val stream = issue(id)
        for (method in listOf(head(stream), get(stream), get(stream))) {
            val redirect = mvc.perform(method)
            assertThat(redirect).hasStatus(307)
            assertThat(redirect.response.getHeader("Location"))
                .isEqualTo("https://download.real-debrid.example/stream/Main.Movie.2025.mkv")
            assertThat(redirect.response.getHeader("Cache-Control")).contains("no-store")
            assertThat(redirect.response.getHeader("Referrer-Policy")).isEqualTo("no-referrer")
        }
        assertThat(mvc.perform(get("/api/playback/streams/not-a-valid-ticket"))).hasStatus(410)
        assertThat(owner.request(delete("/api/connections/${connectionId()}"))).hasStatus(204)
        assertThat(mvc.perform(get(stream))).hasStatus(410)
    }

    @Test
    fun `rejected credentials immediately block old links and new play requests`() {
        val id = copy()
        val stream = issue(id)
        jdbc.update("UPDATE linked_account SET reauthorization_required = true")
        val rejected = mvc.perform(get(stream))
        assertThat(rejected).hasStatus(410)
        assertThat(rejected.response.contentAsString).contains("playback-link-invalid").doesNotContain(stream)
        val result = owner.play(id)
        assertThat(result).hasStatus(409)
        assertThat(result.response.contentAsString).contains("connection-reauthorization-required")
    }

    @Test
    fun `removing a published copy invalidates links even when the account is active`() {
        val id = copy()
        val stream = issue(id)
        jdbc.update("UPDATE inventory_entry SET last_seen_epoch = last_seen_epoch + 1 WHERE id = ?", id)
        assertThat(mvc.perform(head(stream))).hasStatus(410)
        val result = owner.play(id)
        assertThat(result).hasStatus(404)
        assertThat(result.response.contentAsString).contains("playback-copy-unavailable")
    }

    @Test
    fun `replacing a grant during resolution prevents issuing a stale link`() {
        val id = copy()
        val previous = issue(id)
        provider.onUnrestrict = {
            jdbc.update("UPDATE linked_account SET authorization_generation = ?", UUID.randomUUID())
        }
        assertThat(owner.play(id)).hasStatus(409)
        assertThat(mvc.perform(get(previous))).hasStatus(410)
    }

    @Test
    fun `multi-file playback is owner only and verifies provider correspondence on every request`() {
        val id = copy()
        provider.playbackMultiFile = true
        val stranger = Browser().apply {
            signIn("other-user")
            csrf()
        }
        assertThat(stranger.play(id)).hasStatus(404)
        val redirect = mvc.perform(get(issue(id)))
        assertThat(redirect).hasStatus(307)
        assertThat(redirect.response.getHeader("Location"))
            .isEqualTo("https://download.real-debrid.example/stream/Movie.Part1.mkv")
        val wrong = "https://real-debrid.com/d/Wrong.mkv"
        for (links in listOf(listOf(wrong), listOf(wrong, wrong))) {
            provider.playbackLinks = links
            val result = owner.play(id)
            assertThat(result).hasStatus(409)
            assertThat(result.response.contentAsString).contains("playback-unavailable").doesNotContain(wrong)
        }
    }

    @Test
    fun `tickets expire at the encoded instant and enforce size limits`() {
        val now = Instant.parse("2026-01-01T00:00:00Z")
        fun tickets(at: Instant) = PlaybackTickets(codec, playbackSettings, Clock.fixed(at, ZoneOffset.UTC))
        val account =
            AuthorizedAccount(OwnerId(UUID.randomUUID()), LinkedAccountId(UUID.randomUUID()), UUID.randomUUID())
        val id = UUID.randomUUID()
        val target = URI.create("https://download.example/test")
        val link = tickets(now).issue(id, account, target)
        assertThat(link.expiresAt).isEqualTo(now.plus(playbackSettings.ticketLifetime))
        assertThat(tickets(link.expiresAt.minusMillis(1)).validate(link.token).target).isEqualTo(target)
        val tampered = (
            if (link.token.first() == 'A') {
                "B"
            } else {
                "A"
            }
            ) + link.token.drop(1)
        assertThrows<InvalidPlaybackTicketException> { tickets(now).validate(tampered) }
        assertThrows<PlaybackUnavailableException> { tickets(now).issue(id, account, URI.create("http://example.org")) }
        assertThrows<InvalidPlaybackTicketException> { tickets(link.expiresAt).validate(link.token) }
        val oversized = "a".repeat(playbackSettings.maxTicketLength + 1)
        assertThrows<InvalidPlaybackTicketException> { tickets(now).validate(oversized) }
        assertThrows<PlaybackUnavailableException> { tickets(now).issue(id, account, target.resolve(oversized)) }
    }

    @Test
    fun `selection ignores nonvideos and preserves the first equal-size file regardless of case`() {
        val selection = VideoSelection(playbackSettings)
        val paths = listOf("Extras.srt", "Sample.MKV", "Movie.mp4")
        assertThat(selection.largestIndex(paths, { it }, { 50L })).isEqualTo(1)
        assertThrows<PlaybackUnavailableException> { selection.largestIndex(paths.take(1), { it }, { 50L }) }
    }

    private fun seedCopy(connectionId: UUID): UUID {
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
                "Test movie",
            )!!
        jdbc.update(
            """
            INSERT INTO entry_identification (entry_id, media_id, scan_epoch, model, prompt_version, evidence_summary)
            VALUES (?, ?, 1, 'test-model', 'v4', 'synthetic')
            """,
            entryId,
            mediaId,
        )
        return entryId
    }
}
