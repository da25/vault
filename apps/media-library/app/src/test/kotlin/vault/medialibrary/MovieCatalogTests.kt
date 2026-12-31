package vault.medialibrary

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.queryForObject
import vault.medialibrary.catalog.MetadataSource
import vault.medialibrary.catalog.MovieCatalog
import vault.medialibrary.catalog.MovieContribution
import vault.medialibrary.catalog.identity.ExternalMovieId
import vault.medialibrary.catalog.identity.MovieIdentityConflictException
import vault.medialibrary.catalog.identity.MovieWatchConflictException
import vault.medialibrary.catalog.metadata.MovieMetadata
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertFailsWith

internal class MovieCatalogTests : ApplicationIntegrationTest() {
    @Autowired lateinit var movieCatalog: MovieCatalog

    @Test
    fun `conflicting optional enrichment cannot block or redirect a TMDB identification`() {
        val tmdb = ExternalMovieId.Tmdb(723450)
        val simkl = ExternalMovieId.Simkl(723451)
        val imdb = ExternalMovieId.Imdb("tt723452")
        val other = ExternalMovieId.Imdb("tt723453")
        val movie = MovieContribution(MetadataSource.TMDB, listOf(tmdb, imdb), MovieMetadata(title = "Primary"))
        val conflict = MovieContribution(MetadataSource.SIMKL, listOf(simkl, tmdb, other))
        val id = movieCatalog.contributeIdentified(movie, conflict)
        assertThat(movieCatalog.find(imdb)).isEqualTo(id)
        assertThat(movieCatalog.find(simkl)).isNull()
        val existing = movieCatalog.contribute(MovieContribution(MetadataSource.SIMKL, listOf(simkl, other)))
        val bridge = MovieContribution(MetadataSource.SIMKL, listOf(tmdb, simkl))
        assertThat(movieCatalog.contributeIdentified(movie, bridge)).isEqualTo(id)
        assertThat(movieCatalog.find(simkl)).isEqualTo(existing)
        assertThat(existing).isNotEqualTo(id)
        val valid = ExternalMovieId.Simkl(723454)
        val supplement = MovieContribution(MetadataSource.SIMKL, listOf(tmdb, valid), MovieMetadata(logoUrl = "logo"))
        assertThat(movieCatalog.contributeIdentified(movie, supplement)).isEqualTo(id)
        assertThat(movieCatalog.find(valid)).isEqualTo(id)
        assertThat(jdbc.queryForObject<String>("SELECT logo_url FROM media WHERE id = ?", id)).isEqualTo("logo")
    }

    @Test
    fun `namespace and exact ID determine identity even when titles and numeric IDs coincide`() {
        val fields = MovieMetadata(title = "Same", year = 2024)
        val first = MovieContribution(MetadataSource.TMDB, listOf(ExternalMovieId.Tmdb(7)), fields)
        val second = MovieContribution(MetadataSource.SIMKL, listOf(ExternalMovieId.Simkl(7)), fields)
        assertThat(movieCatalog.contribute(first)).isNotEqualTo(movieCatalog.contribute(second))
        assertThat(ExternalMovieId.imdbOrNull("unknown")).isNull()
        assertFailsWith<IllegalArgumentException> { ExternalMovieId.Simkl(-1) }
    }

    @Test
    fun `replaying list metadata preserves unchanged rows while applying new identifiers and corrections`() {
        fun row(id: Long, title: String, extra: List<ExternalMovieId> = emptyList()) = MovieContribution(
            MetadataSource.SIMKL_LIST,
            listOf(ExternalMovieId.Simkl(id)) + extra,
            MovieMetadata(title = title),
        )
        val first = row(1, "First")
        val ids = movieCatalog.contributeBatch(listOf(first, row(2, "Second")))
        fun snapshot() = jdbc.queryForMap(
            """
            SELECT m.ctid::text AS movie, s.ctid::text AS snapshot
            FROM media m JOIN media_metadata_sync s ON m.id = s.media_id
            WHERE m.id = ?
            """.trimIndent(),
            ids.first(),
        )
        val before = snapshot()
        val corrected = row(2, "Corrected", listOf(ExternalMovieId.Tmdb(22)))
        assertThat(movieCatalog.contributeBatch(listOf(first, corrected))).isEqualTo(ids)
        assertThat(snapshot()).isEqualTo(before)
        assertThat(
            jdbc.queryForObject<String>(
                """
                SELECT title FROM media m JOIN media_external_id e ON m.id = e.media_id
                WHERE m.id = ? AND e.source = 'tmdb' AND e.external_id = '22'
                """.trimIndent(),
                ids.last(),
            ),
        ).isEqualTo("Corrected")
    }

    @Test
    fun `only a nonblank Simkl slug updates the link on a movie with multiple identifiers`() {
        val ids = listOf(ExternalMovieId.Simkl(7), ExternalMovieId.Tmdb(8))
        fun attach(slug: String?) = movieCatalog.contribute(
            MovieContribution(MetadataSource.SIMKL_LIST, ids, simklSlug = slug),
        )
        val id = attach("first")
        attach(" corrected ")
        attach("  ")
        attach(null)
        assertThat(
            jdbc
                .queryForList("SELECT source, slug FROM media_external_id WHERE media_id = ?", id)
                .associate { it["source"] to it["slug"] },
        ).isEqualTo(mapOf("simkl" to "corrected", "tmdb" to null))
    }

    @Test
    fun `corrections and incomplete list refreshes preserve preferred fields and never downgrade snapshots`() {
        val ids = listOf(ExternalMovieId.Simkl(1), ExternalMovieId.Tmdb(2))
        fun apply(source: MetadataSource, fields: MovieMetadata, version: Int? = null) =
            movieCatalog.contribute(MovieContribution(source, ids, fields, schemaVersion = version))

        val id = apply(MetadataSource.SIMKL_LIST, MovieMetadata())
        apply(MetadataSource.SIMKL_LIST, MovieMetadata(title = "First"))
        apply(MetadataSource.SIMKL_LIST, MovieMetadata(title = "Corrected"))
        assertThat(jdbc.queryForObject<String>("SELECT title FROM media WHERE id = ?", id)).isEqualTo("Corrected")
        apply(
            MetadataSource.SIMKL,
            MovieMetadata(runtimeMinutes = 111, posterUrl = "detail", genres = listOf("Adventure")),
            2,
        )
        apply(MetadataSource.TMDB, MovieMetadata(title = "Preferred", backdropUrl = "tmdb-art"), 2)
        apply(MetadataSource.TMDB, MovieMetadata(backdropUrl = " ", title = " "), 2)
        apply(MetadataSource.SIMKL_LIST, MovieMetadata(title = "List", posterUrl = "list"))
        apply(MetadataSource.SIMKL, MovieMetadata(runtimeMinutes = 80), 1)
        val row = jdbc.queryForMap("SELECT * FROM media WHERE id = ?", id)
        assertThat(row["title"]).isEqualTo("Preferred")
        assertThat(row["runtime_minutes"]).isEqualTo(111)
        assertThat(row["poster_url"]).isEqualTo("detail")
        assertThat(row["backdrop_url"]).isEqualTo("tmdb-art")
        assertThat(
            jdbc.queryForObject<Int>(
                "SELECT schema_version FROM media_metadata_sync WHERE source = 'simkl' AND media_id = ?",
                id,
            ),
        ).isEqualTo(2)
    }

    @Test
    fun `overlapping imports in reverse order agree on both movie IDs`() {
        val movies = listOf(1L, 2L).map {
            MovieContribution(MetadataSource.SIMKL_LIST, listOf(ExternalMovieId.Simkl(it), ExternalMovieId.Tmdb(it)))
        }
        val ready = CountDownLatch(2)
        Executors.newFixedThreadPool(2).use { executor ->
            val futures = listOf(movies, movies.reversed()).map { batch ->
                executor.submit<List<UUID?>> {
                    ready.countDown()
                    check(ready.await(5, TimeUnit.SECONDS))
                    movieCatalog.contributeBatch(batch)
                }
            }
            val ids = futures.first().get(10, TimeUnit.SECONDS)
            assertThat(ids).doesNotContainNull().doesNotHaveDuplicates()
            assertThat(futures.last().get(10, TimeUnit.SECONDS)).isEqualTo(ids.reversed())
        }
        assertThat(movieCatalog.contributeBatch(listOf(movies.first(), movies.first()))).containsExactly(null, null)
    }

    @Test
    fun `conflicting watch dates never select a winner and unrelated batch rows still commit`() {
        val owner = UUID.randomUUID()
        val account = UUID.randomUUID()
        jdbc.update("INSERT INTO app_user (id, email, display_name) VALUES (?, 'a@example.test', 'A')", owner)
        jdbc.update(
            """INSERT INTO linked_account (id, user_id, provider, external_account_id, credentials)
               VALUES (?, ?, 'simkl', '101', 'test')""",
            account,
            owner,
        )
        val tmdb = ExternalMovieId.Tmdb(77)
        val simkl = ExternalMovieId.Simkl(88)
        val a = movieCatalog.contribute(MovieContribution(MetadataSource.TMDB, listOf(tmdb)))
        val b = movieCatalog.contribute(MovieContribution(MetadataSource.SIMKL, listOf(simkl)))
        jdbc.update(
            """INSERT INTO watch_status (account_id, media_id, status, added_at, watched_at)
                VALUES (?, ?, 'watched', null, '2025-01-01'), (?, ?, 'plan_to_watch', '2026-01-01', null)""",
            account,
            a,
            account,
            b,
        )
        val bridge = MovieContribution(MetadataSource.SIMKL_LIST, listOf(tmdb, simkl))
        assertFailsWith<MovieWatchConflictException> { movieCatalog.contribute(bridge) }
        val unrelated = MovieContribution(MetadataSource.SIMKL_LIST, listOf(ExternalMovieId.Simkl(99)))
        val result = movieCatalog.contributeBatch(listOf(bridge, unrelated))
        assertThat(result.first()).isNull()
        assertThat(result.last()).isNotNull()
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM watch_status")).isEqualTo(2)
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM media")).isEqualTo(3)
    }

    @Test
    fun `a bridge between contradictory TMDB identities cannot collapse two movies`() {
        val a = ExternalMovieId.Tmdb(1)
        val b = ExternalMovieId.Tmdb(2)
        val c = ExternalMovieId.Imdb("tt0000002")
        fun save(vararg ids: ExternalMovieId) = movieCatalog.contribute(
            MovieContribution(MetadataSource.TMDB, ids.toList(), MovieMetadata(title = "Movie")),
        )
        val first = save(a)
        val second = save(b, c)
        assertFailsWith<IllegalArgumentException> { save(a, b) }
        assertFailsWith<MovieIdentityConflictException> { save(a, c) }
        assertThat(save(a)).isEqualTo(first)
        assertThat(save(b, c)).isEqualTo(second)
        assertThat(first).isNotEqualTo(second)
    }

    @Test
    fun `TMDB core fields take precedence while Simkl enriches non-core fields without clobbering TMDB backdrop`() {
        val tmdbMediaId =
            movieCatalog.contribute(
                MovieContribution(
                    source = MetadataSource.TMDB,
                    identifiers =
                    listOf(
                        ExternalMovieId.Tmdb(1368337),
                        ExternalMovieId.Imdb("tt33764258"),
                    ),
                    metadata = MovieMetadata(
                        title = "The Odyssey",
                        year = 2026,
                        backdropUrl = "https://assets.fanart.tv/fanart/the-odyssey.jpg",
                        youtubeTrailerKey = "tmdb-trailer",
                    ),
                    schemaVersion = 1,
                ),
            )

        val simklResolvedId =
            movieCatalog.contribute(
                MovieContribution(
                    source = MetadataSource.SIMKL,
                    identifiers =
                    listOf(
                        ExternalMovieId.Simkl(2152810),
                        ExternalMovieId.Tmdb(1368337),
                    ),
                    metadata = MovieMetadata(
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
                    ),
                    schemaVersion = 1,
                ),
            )

        assertThat(simklResolvedId).isEqualTo(tmdbMediaId)
        val row = jdbc.queryForMap("SELECT * FROM media WHERE id = ?", tmdbMediaId)
        assertThat(row["title"]).isEqualTo("The Odyssey")
        assertThat(row["year"]).isEqualTo(2026)
        assertThat(row["backdrop_url"]).isEqualTo("https://assets.fanart.tv/fanart/the-odyssey.jpg")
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
            movieCatalog.contribute(
                MovieContribution(
                    source = MetadataSource.TMDB,
                    identifiers = listOf(ExternalMovieId.Tmdb(777)),
                    metadata = MovieMetadata(
                        title = "Canonical Title",
                        year = 2025,
                        backdropUrl = "https://assets.fanart.tv/fanart/777.jpg",
                    ),
                    schemaVersion = 1,
                ),
            )
        val simklOnlyMediaId =
            movieCatalog.contribute(
                MovieContribution(
                    source = MetadataSource.SIMKL,
                    identifiers = listOf(ExternalMovieId.Simkl(888)),
                    metadata = MovieMetadata(
                        title = "Simkl Title",
                        logoUrl = "https://simkl.in/logos/888_w.avif",
                    ),
                    simklSlug = "slug-888",
                    schemaVersion = 1,
                ),
            )
        assertThat(simklOnlyMediaId).isNotEqualTo(tmdbMediaId)
        jdbc.update(
            "INSERT INTO watch_status (account_id, media_id, status) VALUES (?, ?, 'plan_to_watch')",
            simklAccountId,
            simklOnlyMediaId,
        )

        val otherOwner = UUID.randomUUID()
        val otherAccount = UUID.randomUUID()
        jdbc.update("INSERT INTO app_user (id, email, display_name) VALUES (?, 'other@test', 'Other')", otherOwner)
        jdbc.update(
            "INSERT INTO linked_account (id, user_id, provider, external_account_id, credentials) VALUES (?, ?, 'simkl', '998', 'test')",
            otherAccount,
            otherOwner,
        )
        jdbc.update(
            "INSERT INTO watch_status (account_id, media_id, status) VALUES (?, ?, 'watched')",
            otherAccount,
            tmdbMediaId,
        )

        val mergedId =
            movieCatalog.contribute(
                MovieContribution(
                    source = MetadataSource.SIMKL,
                    identifiers =
                    listOf(
                        ExternalMovieId.Simkl(888),
                        ExternalMovieId.Tmdb(777),
                    ),
                    metadata = MovieMetadata(
                        runtimeMinutes = 112,
                    ),
                    schemaVersion = 1,
                ),
            )

        assertThat(mergedId).isEqualTo(tmdbMediaId)
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM media")).isEqualTo(1)
        val statuses = jdbc
            .queryForList(
                "SELECT account_id, status FROM watch_status WHERE media_id = ?",
                mergedId,
            ).associate { it["account_id"] to it["status"] }
        assertThat(statuses).isEqualTo(mapOf(simklAccountId to "plan_to_watch", otherAccount to "watched"))
        jdbc.update("DELETE FROM watch_status WHERE media_id = ?", mergedId)
        val row = jdbc.queryForMap(
            "SELECT backdrop_url, logo_url, runtime_minutes FROM media WHERE id = ?",
            tmdbMediaId,
        )
        assertThat(row["backdrop_url"]).isEqualTo("https://assets.fanart.tv/fanart/777.jpg")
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
                            movieCatalog.contribute(
                                MovieContribution(
                                    source = MetadataSource.TMDB,
                                    identifiers =
                                    listOf(
                                        ExternalMovieId.Tmdb(555555),
                                        ExternalMovieId.Imdb("tt5555555"),
                                    ),
                                    metadata = MovieMetadata(
                                        title = "Concurrent Movie $index",
                                        year = 2026,
                                    ),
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
}
