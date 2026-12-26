package vault.medialibrary

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import vault.medialibrary.media.MediaRepository
import java.util.UUID

internal class UserLibraryLookupTests : ApplicationIntegrationTest() {
    @Autowired lateinit var media: MediaRepository

    @Test
    fun `findMovies matches by tmdbId, falls back to imdbId, excludes stale entries, and isolates by userId`() {
        val userA = UUID.fromString("0194b8a0-0000-7000-8000-000000000001")
        val userB = UUID.fromString("0194b8a0-0000-7000-8000-000000000002")
        val connA = UUID.fromString("0194b8a0-0000-7000-8000-000000000010")
        val connB = UUID.fromString("0194b8a0-0000-7000-8000-000000000020")
        val mediaOwned = UUID.fromString("0194b8a0-0000-7000-8000-000000000101")
        val mediaImdbOnly = UUID.fromString("0194b8a0-0000-7000-8000-000000000102")
        val mediaStale = UUID.fromString("0194b8a0-0000-7000-8000-000000000103")
        val mediaOtherUser = UUID.fromString("0194b8a0-0000-7000-8000-000000000104")

        jdbc.update(
            "INSERT INTO app_user (id, email, display_name) VALUES (?, 'a@example.test', 'User A'), (?, 'b@example.test', 'User B')",
            userA,
            userB,
        )
        jdbc.update(
            """
            INSERT INTO linked_account (id, user_id, provider, external_account_id, credentials, authorization_generation)
            VALUES (?, ?, 'real_debrid', '101', E'\\x00', ?),
                   (?, ?, 'real_debrid', '202', E'\\x00', ?)
            """.trimIndent(),
            connA,
            userA,
            UUID.randomUUID(),
            connB,
            userB,
            UUID.randomUUID(),
        )
        jdbc.update(
            "INSERT INTO inventory_sync (account_id, completed_epoch) VALUES (?, 5), (?, 5)",
            connA,
            connB,
        )
        jdbc.update(
            """
            INSERT INTO media (id, type, title, year) VALUES
                (?, 'movie', 'Owned Movie', 2025),
                (?, 'movie', 'Imdb Fallback Movie', 2024),
                (?, 'movie', 'Stale Movie', 2023),
                (?, 'movie', 'Other User Movie', 2022)
            """.trimIndent(),
            mediaOwned,
            mediaImdbOnly,
            mediaStale,
            mediaOtherUser,
        )
        jdbc.update(
            """
            INSERT INTO media_external_id (media_id, source, external_id) VALUES
                (?, 'tmdb', '1001'), (?, 'imdb', 'tt0001001'),
                (?, 'tmdb', '1002'), (?, 'imdb', 'tt0001002'),
                (?, 'tmdb', '1003'), (?, 'imdb', 'tt0001003'),
                (?, 'tmdb', '1004'), (?, 'imdb', 'tt0001004')
            """.trimIndent(),
            mediaOwned,
            mediaOwned,
            mediaImdbOnly,
            mediaImdbOnly,
            mediaStale,
            mediaStale,
            mediaOtherUser,
            mediaOtherUser,
        )
        val entryOwned = UUID.fromString("0194b8a0-0000-7000-8000-000000000201")
        val entryImdb = UUID.fromString("0194b8a0-0000-7000-8000-000000000202")
        val entryStale = UUID.fromString("0194b8a0-0000-7000-8000-000000000203")
        val entryOtherUser = UUID.fromString("0194b8a0-0000-7000-8000-000000000204")
        jdbc.update(
            """
            INSERT INTO inventory_entry (id, account_id, source_id, name, hash, size_bytes, status, added_at, last_seen_epoch) VALUES
                (?, ?, 'src-1', 'Owned 4K',  '0123456789012345678901234567890123456701', 5000, 'downloaded', '2026-01-01T00:00:01Z', 5),
                (?, ?, 'src-2', 'Imdb 4K',   '0123456789012345678901234567890123456702', 4000, 'downloaded', '2026-01-01T00:00:02Z', 6),
                (?, ?, 'src-3', 'Stale 4K',  '0123456789012345678901234567890123456703', 3000, 'downloaded', '2026-01-01T00:00:03Z', 4),
                (?, ?, 'src-4', 'Other 4K',  '0123456789012345678901234567890123456704', 2000, 'downloaded', '2026-01-01T00:00:04Z', 5)
            """.trimIndent(),
            entryOwned,
            connA,
            entryImdb,
            connA,
            entryStale,
            connA,
            entryOtherUser,
            connB,
        )
        jdbc.update(
            """
            INSERT INTO entry_identification (entry_id, media_id, scan_epoch, model, prompt_version, evidence_summary) VALUES
                (?, ?, 1, 'test-model', 'v4', 'synthetic'),
                (?, ?, 1, 'test-model', 'v4', 'synthetic'),
                (?, ?, 1, 'test-model', 'v4', 'synthetic'),
                (?, ?, 1, 'test-model', 'v4', 'synthetic')
            """.trimIndent(),
            entryOwned,
            mediaOwned,
            entryImdb,
            mediaImdbOnly,
            entryStale,
            mediaStale,
            entryOtherUser,
            mediaOtherUser,
        )

        // Empty input short-circuits cleanly
        assertThat(media.findMovies(userA, emptySet(), emptySet())).isEqualTo(UserLibraryMatches())

        val matches =
            media.findMovies(
                userId = userA,
                tmdbIds = setOf(1001L, 1003L, 1004L),
                imdbIds = setOf("tt0001002", "tt0001003", "tt0001004"),
            )

        // Matches by tmdbId
        assertThat(matches.resolve(1001L, null)).isEqualTo(mediaOwned)
        // Falls back to imdbId when tmdbId is null or not found
        assertThat(matches.resolve(null, "tt0001002")).isEqualTo(mediaImdbOnly)
        assertThat(matches.resolve(9999L, "tt0001002")).isEqualTo(mediaImdbOnly)
        // Excludes stale entries (last_seen_epoch 4 < completed_epoch 5)
        assertThat(matches.resolve(1003L, "tt0001003")).isNull()
        // Isolates by userId (owned by userB, not userA)
        assertThat(matches.resolve(1004L, "tt0001004")).isNull()

        // Verify userB sees only userB's movie
        val userBMatches = media.findMovies(userB, setOf(1001L, 1004L), emptySet())
        assertThat(userBMatches.resolve(1004L, null)).isEqualTo(mediaOtherUser)
        assertThat(userBMatches.resolve(1001L, null)).isNull()

        // Verify imdbIds-only query works
        val imdbOnlyMatches = media.findMovies(userA, emptySet(), setOf("tt0001002"))
        assertThat(imdbOnlyMatches.resolve(null, "tt0001002")).isEqualTo(mediaImdbOnly)
    }
}
