package vault.medialibrary

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.queryForObject
import vault.medialibrary.persistence.CanonicalMediaRepository
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

internal class CanonicalMediaRepositoryTests : ApplicationIntegrationTest() {
    @Autowired lateinit var canonicalMedia: CanonicalMediaRepository

    @Test
    fun `TMDB core fields take precedence while Simkl enriches fanart, logo, and rich metadata`() {
        val tmdbMediaId =
            canonicalMedia.upsertMovie(
                CanonicalMovieUpsert(
                    source = MediaMetadataSources.TMDB,
                    externalIds =
                    listOf(
                        ExternalIdRef(MediaMetadataSources.TMDB, "1368337"),
                        ExternalIdRef(MediaMetadataSources.IMDB, "tt33764258"),
                    ),
                    title = "The Odyssey",
                    year = 2026,
                    backdropUrl = "https://image.tmdb.org/t/p/w1280/the-odyssey.jpg",
                    youtubeTrailerKey = "tmdb-trailer",
                    authoritativeCoreFields = true,
                    schemaVersion = 1,
                ),
            )

        val simklResolvedId =
            canonicalMedia.upsertMovie(
                CanonicalMovieUpsert(
                    source = MediaMetadataSources.SIMKL,
                    externalIds =
                    listOf(
                        ExternalIdRef(MediaMetadataSources.SIMKL, "2152810", "the-odyssey"),
                        ExternalIdRef(MediaMetadataSources.TMDB, "1368337"),
                    ),
                    title = "Different Simkl Title",
                    year = 2025,
                    releasedDate = LocalDate.of(2026, 7, 17),
                    runtimeMinutes = 145,
                    director = "Christopher Nolan",
                    genres = listOf("Action", "Drama"),
                    overview = "Epic journey.",
                    originalLanguage = "en",
                    country = "US",
                    certification = "PG-13",
                    backdropUrl = "https://simkl.in/fanart/21/2152810_mobile.webp",
                    logoUrl = "https://simkl.in/logos/21/2152810_w.avif",
                    youtubeTrailerKey = "simkl-trailer",
                    authoritativeCoreFields = false,
                    schemaVersion = 1,
                ),
            )

        assertThat(simklResolvedId).isEqualTo(tmdbMediaId)
        val row = jdbc.queryForMap("SELECT * FROM media WHERE id = ?", tmdbMediaId)
        assertThat(row["title"]).isEqualTo("The Odyssey")
        assertThat(row["year"]).isEqualTo(2026)
        assertThat(row["backdrop_url"]).isEqualTo("https://simkl.in/fanart/21/2152810_mobile.webp")
        assertThat(row["youtube_trailer_key"]).isEqualTo("tmdb-trailer")
        assertThat(row["logo_url"]).isEqualTo("https://simkl.in/logos/21/2152810_w.avif")
        assertThat(row["director"]).isEqualTo("Christopher Nolan")
        assertThat(row["runtime_minutes"]).isEqualTo(145)
        assertThat(row["released_date"].toString()).isEqualTo("2026-07-17")
    }

    @Test
    fun `merges duplicate media rows when a Simkl-only movie later links to an existing TMDB movie`() {
        val userId = UUID.randomUUID()
        val simklAccountId = UUID.randomUUID()
        jdbc.update("INSERT INTO app_user (id, email, display_name) VALUES (?, 'merge@test', 'Merge')", userId)
        jdbc.update(
            """
            INSERT INTO linked_account (id, user_id, provider, external_account_id, credentials, authorization_generation)
            VALUES (?, ?, 'simkl', '999', E'\\x00', ?)
            """.trimIndent(),
            simklAccountId,
            userId,
            UUID.randomUUID(),
        )

        val tmdbMediaId =
            canonicalMedia.upsertMovie(
                CanonicalMovieUpsert(
                    source = MediaMetadataSources.TMDB,
                    externalIds = listOf(ExternalIdRef(MediaMetadataSources.TMDB, "777")),
                    title = "Canonical Title",
                    year = 2025,
                    backdropUrl = "https://image.tmdb.org/t/p/w1280/777.jpg",
                    authoritativeCoreFields = true,
                    schemaVersion = 1,
                ),
            )
        val simklOnlyMediaId =
            canonicalMedia.upsertMovie(
                CanonicalMovieUpsert(
                    source = MediaMetadataSources.SIMKL,
                    externalIds = listOf(ExternalIdRef(MediaMetadataSources.SIMKL, "888", "slug-888")),
                    title = "Simkl Title",
                    logoUrl = "https://simkl.in/logos/888_w.avif",
                    authoritativeCoreFields = false,
                    schemaVersion = 1,
                ),
            )
        assertThat(simklOnlyMediaId).isNotEqualTo(tmdbMediaId)
        jdbc.update(
            "INSERT INTO watch_status (account_id, media_id, status) VALUES (?, ?, 'plan_to_watch')",
            simklAccountId,
            simklOnlyMediaId,
        )

        val mergedId =
            canonicalMedia.upsertMovie(
                CanonicalMovieUpsert(
                    source = MediaMetadataSources.SIMKL,
                    externalIds =
                    listOf(
                        ExternalIdRef(MediaMetadataSources.SIMKL, "888", "slug-888"),
                        ExternalIdRef(MediaMetadataSources.TMDB, "777"),
                    ),
                    runtimeMinutes = 112,
                    authoritativeCoreFields = false,
                    schemaVersion = 1,
                ),
            )

        assertThat(mergedId).isEqualTo(tmdbMediaId)
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM media")).isEqualTo(1)
        val watchMediaId =
            jdbc.queryForObject<UUID>(
                "SELECT media_id FROM watch_status WHERE account_id = ?",
                simklAccountId,
            )
        assertThat(watchMediaId).isEqualTo(tmdbMediaId)
        val row = jdbc.queryForMap(
            "SELECT backdrop_url, logo_url, runtime_minutes FROM media WHERE id = ?",
            tmdbMediaId,
        )
        assertThat(row["backdrop_url"]).isEqualTo("https://image.tmdb.org/t/p/w1280/777.jpg")
        assertThat(row["logo_url"]).isEqualTo("https://simkl.in/logos/888_w.avif")
        assertThat(row["runtime_minutes"]).isEqualTo(112)
    }

    @Test
    fun `concurrent first-insert upserts for the same movie serialize cleanly into one row`() {
        val threads = 8
        val ready = CountDownLatch(threads)
        val start = CountDownLatch(1)
        val ids =
            Executors.newFixedThreadPool(threads).use { executor ->
                val futures =
                    (1..threads).map { index ->
                        executor.submit<UUID> {
                            ready.countDown()
                            start.await()
                            canonicalMedia.upsertMovie(
                                CanonicalMovieUpsert(
                                    source = MediaMetadataSources.TMDB,
                                    externalIds =
                                    listOf(
                                        ExternalIdRef(MediaMetadataSources.TMDB, "555555"),
                                        ExternalIdRef(MediaMetadataSources.IMDB, "tt5555555"),
                                    ),
                                    title = "Concurrent Movie $index",
                                    year = 2026,
                                    authoritativeCoreFields = true,
                                    schemaVersion = 1,
                                ),
                            )
                        }
                    }
                ready.await()
                start.countDown()
                futures.map { it.get() }
            }

        assertThat(ids.toSet()).hasSize(1)
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM media")).isEqualTo(1)
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM media_external_id")).isEqualTo(2)
    }

    @Test
    fun `batch upsertMovies handles new, existing, and duplicate-merge rows in one transaction`() {
        val existingTmdbId =
            canonicalMedia.upsertMovie(
                CanonicalMovieUpsert(
                    source = MediaMetadataSources.TMDB,
                    externalIds = listOf(ExternalIdRef(MediaMetadataSources.TMDB, "1001")),
                    title = "Authoritative TMDB Title",
                    year = 2024,
                    authoritativeCoreFields = true,
                ),
            )
        val mergePrimaryId =
            canonicalMedia.upsertMovie(
                CanonicalMovieUpsert(
                    source = MediaMetadataSources.TMDB,
                    externalIds = listOf(ExternalIdRef(MediaMetadataSources.TMDB, "2001")),
                    title = "Merge Primary",
                    year = 2023,
                    authoritativeCoreFields = true,
                ),
            )
        canonicalMedia.upsertMovie(
            CanonicalMovieUpsert(
                source = MediaMetadataSources.SIMKL,
                externalIds = listOf(ExternalIdRef(MediaMetadataSources.SIMKL, "2002", "merge-dup")),
                title = "Merge Duplicate",
                year = 2023,
                posterUrl = "https://simkl.in/posters/2002_w.webp",
                authoritativeCoreFields = false,
            ),
        )

        val resolved =
            canonicalMedia.upsertMovies(
                listOf(
                    CanonicalMovieUpsert(
                        source = MediaMetadataSources.SIMKL,
                        externalIds =
                        listOf(
                            ExternalIdRef(MediaMetadataSources.SIMKL, "1002", "existing-simkl"),
                            ExternalIdRef(MediaMetadataSources.TMDB, "1001"),
                        ),
                        title = "Simkl Fallback Title",
                        year = 2020,
                        posterUrl = "https://simkl.in/posters/1002_w.webp",
                        authoritativeCoreFields = false,
                    ),
                    CanonicalMovieUpsert(
                        source = MediaMetadataSources.SIMKL,
                        externalIds =
                        listOf(
                            ExternalIdRef(MediaMetadataSources.SIMKL, "3001", "brand-new"),
                            ExternalIdRef(MediaMetadataSources.IMDB, "tt3001"),
                        ),
                        title = "Brand New Movie",
                        year = 2026,
                        posterUrl = "https://simkl.in/posters/3001_w.webp",
                        authoritativeCoreFields = false,
                    ),
                    CanonicalMovieUpsert(
                        source = MediaMetadataSources.SIMKL,
                        externalIds =
                        listOf(
                            ExternalIdRef(MediaMetadataSources.SIMKL, "2002", "merge-dup"),
                            ExternalIdRef(MediaMetadataSources.TMDB, "2001"),
                        ),
                        title = "Merge Trigger",
                        year = 2023,
                        authoritativeCoreFields = false,
                    ),
                ),
            )

        assertThat(resolved).hasSize(3)
        assertThat(resolved[0]).isEqualTo(existingTmdbId)
        assertThat(resolved[2]).isEqualTo(mergePrimaryId)
        assertThat(resolved[1]).isNotIn(existingTmdbId, mergePrimaryId)
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM media")).isEqualTo(3)

        val existingRow = jdbc.queryForMap("SELECT title, year, poster_url FROM media WHERE id = ?", existingTmdbId)
        assertThat(existingRow["title"]).isEqualTo("Authoritative TMDB Title")
        assertThat(existingRow["year"]).isEqualTo(2024)
        assertThat(existingRow["poster_url"]).isEqualTo("https://simkl.in/posters/1002_w.webp")

        val brandNewRow = jdbc.queryForMap("SELECT title, year FROM media WHERE id = ?", resolved[1])
        assertThat(brandNewRow["title"]).isEqualTo("Brand New Movie")
        assertThat(brandNewRow["year"]).isEqualTo(2026)
    }
}
