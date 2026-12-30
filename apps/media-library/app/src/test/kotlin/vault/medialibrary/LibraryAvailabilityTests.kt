package vault.medialibrary

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import vault.medialibrary.library.query.LibraryQueries
import java.util.UUID

internal class LibraryAvailabilityTests : ApplicationIntegrationTest() {
    @Autowired lateinit var library: LibraryQueries

    @Test
    fun `only the published epoch contributes to availability for each owner`() {
        val userA = UUID.fromString("0194b8a0-0000-7000-8000-000000000001")
        val userB = UUID.fromString("0194b8a0-0000-7000-8000-000000000002")
        val connA = UUID.fromString("0194b8a0-0000-7000-8000-000000000010")
        val connB = UUID.fromString("0194b8a0-0000-7000-8000-000000000020")
        val mediaOwned = UUID.fromString("0194b8a0-0000-7000-8000-000000000101")
        val mediaOwnedSecond = UUID.fromString("0194b8a0-0000-7000-8000-000000000102")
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
                (?, 'movie', 'Second Owned Movie', 2024),
                (?, 'movie', 'Stale Movie', 2023),
                (?, 'movie', 'Other User Movie', 2022)
            """.trimIndent(),
            mediaOwned,
            mediaOwnedSecond,
            mediaStale,
            mediaOtherUser,
        )
        val entryOwned = UUID.fromString("0194b8a0-0000-7000-8000-000000000201")
        val entryOwnedSecond = UUID.fromString("0194b8a0-0000-7000-8000-000000000202")
        val entryStale = UUID.fromString("0194b8a0-0000-7000-8000-000000000203")
        val entryOtherUser = UUID.fromString("0194b8a0-0000-7000-8000-000000000204")
        jdbc.update(
            """
            INSERT INTO inventory_entry (id, account_id, source_id, name, hash, size_bytes, status, added_at, last_seen_epoch) VALUES
                (?, ?, 'src-1', 'Owned 4K',  '0123456789012345678901234567890123456701', 5000, 'downloaded', '2026-01-01T00:00:01Z', 5),
                (?, ?, 'src-2', 'Second 4K', '0123456789012345678901234567890123456702', 4000, 'downloaded', '2026-01-01T00:00:02Z', 6),
                (?, ?, 'src-3', 'Stale 4K',  '0123456789012345678901234567890123456703', 3000, 'downloaded', '2026-01-01T00:00:03Z', 4),
                (?, ?, 'src-4', 'Other 4K',  '0123456789012345678901234567890123456704', 2000, 'downloaded', '2026-01-01T00:00:04Z', 5)
            """.trimIndent(),
            entryOwned,
            connA,
            entryOwnedSecond,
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
            entryOwnedSecond,
            mediaOwnedSecond,
            entryStale,
            mediaStale,
            entryOtherUser,
            mediaOtherUser,
        )

        val allMediaIds = setOf(mediaOwned, mediaOwnedSecond, mediaStale, mediaOtherUser)
        assertThat(library.availableMovieIds(userA, emptySet())).isEmpty()
        assertThat(library.availableMovieIds(userA, allMediaIds))
            .containsExactly(mediaOwned)

        jdbc.update("UPDATE inventory_sync SET completed_epoch = 6 WHERE account_id = ?", connA)
        assertThat(library.availableMovieIds(userA, allMediaIds))
            .containsExactly(mediaOwnedSecond)
        assertThat(library.availableMovieIds(userB, allMediaIds))
            .containsExactly(mediaOtherUser)
    }
}
