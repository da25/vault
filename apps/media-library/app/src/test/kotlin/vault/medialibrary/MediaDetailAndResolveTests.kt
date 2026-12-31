package vault.medialibrary

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.context.jdbc.Sql
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import vault.medialibrary.catalog.MetadataSource
import vault.medialibrary.catalog.MovieCatalog
import vault.medialibrary.catalog.MovieContribution
import vault.medialibrary.catalog.identity.ExternalMovieId
import vault.medialibrary.catalog.metadata.MovieMetadata
import vault.medialibrary.jooq.enums.ServiceProvider
import java.time.LocalDate
import java.util.UUID

internal class MediaDetailAndResolveTests : ApplicationIntegrationTest() {
    @Autowired
    private lateinit var canonicalMediaStore: MovieCatalog

    @Test
    fun `getMedia returns full MediaDetail for 0-copy catalog movie`() {
        val browser = Browser()
        browser.signIn("detail-zero-copy")

        val mediaId =
            canonicalMediaStore.contribute(
                MovieContribution(
                    source = MetadataSource.SIMKL,
                    simklSlug = "the-odyssey",
                    identifiers = listOf(
                        ExternalMovieId.Simkl(991001),
                        ExternalMovieId.Tmdb(1368337),
                        ExternalMovieId.Imdb("tt33764258"),
                    ),
                    metadata = MovieMetadata(
                        title = "The Odyssey",
                        year = 2026,
                        releasedDate = LocalDate.of(2026, 7, 17),
                        runtimeMinutes = 173,
                        director = "Christopher Nolan",
                        genres = listOf("Action", "Adventure"),
                        overview = "Odysseus faces his perilous journey home.",
                        certification = "PG-13",
                        backdropUrl = "https://wsrv.nl/?url=https://simkl.in/fanart/test_medium.webp",
                        logoUrl = "https://wsrv.nl/?url=https://simkl.in/fanart/test_logo.webp",
                        youtubeTrailerKey = "Mzw2ttJD2qQ",
                    ),
                ),
            )

        val response = browser.request(get("/api/media/$mediaId"))
        assertThat(response).hasStatusOk()
        val body = json.readTree(response.response.contentAsString)
        assertThat(body["id"].asString()).isEqualTo(mediaId.toString())
        assertThat(body["title"].asString()).isEqualTo("The Odyssey")
        assertThat(body["year"].asInt()).isEqualTo(2026)
        assertThat(body["director"].asString()).isEqualTo("Christopher Nolan")
        assertThat(body["certification"].asString()).isEqualTo("PG-13")
        assertThat(body["overview"].asString()).isEqualTo("Odysseus faces his perilous journey home.")
        assertThat(body["watchStatus"].asString()).isEqualTo("NONE")
        assertThat(body["watched"].asBoolean()).isFalse()
        assertThat(body["entries"].toList()).isEmpty()
        assertThat(body["externalIds"]["simklId"].asLong()).isEqualTo(991001L)
        assertThat(body["externalIds"]["simklUrl"].asString()).isEqualTo("https://simkl.com/movies/991001/the-odyssey")
        assertThat(body["externalIds"]["tmdbId"].asLong()).isEqualTo(1368337L)
        assertThat(body["externalIds"]["imdbId"].asString()).isEqualTo("tt33764258")

        // POST /api/media/resolve on already-known IDs returns immediately from DB without external calls.
        browser.csrf()
        for ((provider, extId) in listOf("simkl" to "991001", "tmdb" to "1368337", "imdb" to "tt33764258")) {
            val resolveRes =
                browser.request(
                    post("/api/media/resolve")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""{"provider":"$provider","type":"movie","externalId":"$extId"}"""),
                )
            assertThat(resolveRes).hasStatusOk()
            assertThat(json.readTree(resolveRes.response.contentAsString)["mediaId"].asString())
                .isEqualTo(mediaId.toString())
        }

        // Invalid resolve parameters return 400.
        assertThat(
            browser.request(
                post("/api/media/resolve")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"provider":"invalid","type":"movie","externalId":"123"}"""),
            ),
        ).hasStatus(400)
        assertThat(
            browser.request(
                post("/api/media/resolve")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"provider":"imdb","type":"movie","externalId":"not-an-imdb-id"}"""),
            ),
        ).hasStatus(400)
    }

    @Test
    @Sql("/sql/library.sql")
    fun `movie detail includes all owned copies across accounts without a page limit`() {
        val browser = Browser()
        val owner = browser.signIn("google-42").id
        val other = Browser().signIn("other").id
        val movie = "0194b8a0-0000-7000-8000-000000000101"
        fun addCopies(user: UUID, count: Int): UUID {
            val account = connections.linkInventoryAccount(ServiceProvider.real_debrid, user, "99", byteArrayOf(1))
            jdbc.update(
                """
                WITH copies AS (
                    INSERT INTO inventory_entry (account_id, source_id, name, hash, size_bytes, status, added_at)
                    SELECT ?, n::text, 'Copy ' || n, lpad(n::text, 40, '0'), 9000, 'downloaded', now()
                    FROM generate_series(1, ?) n RETURNING id
                )
                INSERT INTO entry_identification
                    (entry_id, media_id, scan_epoch, model, prompt_version, evidence_summary, video_resolution)
                SELECT id, '$movie', 1, 'test', 'v1', 'fixture', '2160p' FROM copies
                """.trimIndent(),
                account,
                count,
            )
            return account
        }
        val second = addCopies(owner, 105)
        addCopies(other, 1)
        jdbc.update("UPDATE linked_account SET reauthorization_required = true WHERE id = ?", second)
        val response = browser.request(get("/api/media/$movie"))
        assertThat(response).hasStatusOk()
        val entries = json.readTree(response.response.contentAsString)["entries"].toList()
        assertThat(entries).hasSize(108)
        assertThat(entries.take(3).map { it["name"].asString() })
            .containsExactly("Charlie Remux", "Charlie 4K", "Charlie 1080p")
        assertThat(entries.drop(3).map { it["connectionId"].asString() }).containsOnly(second.toString())
        assertThat(entries.drop(3).map { it["id"].asString() }).isSorted.doesNotHaveDuplicates()
    }

    @Test
    @Sql(scripts = ["/sql/library.sql"], executionPhase = Sql.ExecutionPhase.BEFORE_TEST_METHOD)
    fun `getMedia returns active copies sorted by resolution tier then size descending`() {
        val browser = Browser()
        browser.signIn("google-42")

        val response = browser.request(get("/api/media/0194b8a0-0000-7000-8000-000000000101"))
        assertThat(response).hasStatusOk()
        val body = json.readTree(response.response.contentAsString)
        assertThat(body["title"].asString()).isEqualTo("Charlie")
        assertThat(body["entries"].toList().map { it["name"].asString() })
            .containsExactly("Charlie Remux", "Charlie 4K", "Charlie 1080p")
    }
}
