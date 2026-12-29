package vault.medialibrary

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.context.jdbc.Sql
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import java.time.LocalDate

internal class MediaDetailAndResolveTests : ApplicationIntegrationTest() {
    @Autowired
    private lateinit var canonicalMediaStore: CanonicalMediaStore

    @Test
    fun `getMedia returns full MediaDetail for 0-copy catalog movie`() {
        val browser = Browser()
        browser.signIn("detail-zero-copy")

        val mediaId =
            canonicalMediaStore.upsertMovie(
                CanonicalMovieUpsert(
                    source = MediaMetadataSources.SIMKL,
                    externalIds =
                    listOf(
                        ExternalIdRef(MediaMetadataSources.SIMKL, "991001", slug = "the-odyssey"),
                        ExternalIdRef(MediaMetadataSources.TMDB, "1368337"),
                        ExternalIdRef(MediaMetadataSources.IMDB, "tt33764258"),
                    ),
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

        // Lookup by simkl, tmdb, and imdb all return the canonical UUID without external calls.
        for ((provider, extId) in listOf("simkl" to "991001", "tmdb" to "1368337", "imdb" to "tt33764258")) {
            val lookupRes =
                browser.request(
                    get("/api/media/lookup")
                        .param("provider", provider)
                        .param("type", "movie")
                        .param("externalId", extId),
                )
            assertThat(lookupRes).hasStatusOk()
            assertThat(json.readTree(lookupRes.response.contentAsString)["mediaId"].asString())
                .isEqualTo(mediaId.toString())
        }

        // POST /api/media/resolve on an already-known ID returns immediately from DB.
        browser.csrf()
        val resolveRes =
            browser.request(
                post("/api/media/resolve")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"provider":"simkl","type":"movie","externalId":"991001"}"""),
            )
        assertThat(resolveRes).hasStatusOk()
        assertThat(json.readTree(resolveRes.response.contentAsString)["mediaId"].asString())
            .isEqualTo(mediaId.toString())

        // Invalid lookup parameters return 400; unseen IDs return 404.
        assertThat(
            browser.request(
                get("/api/media/lookup")
                    .param("provider", "invalid")
                    .param("externalId", "123"),
            ),
        ).hasStatus(400)
        assertThat(
            browser.request(
                get("/api/media/lookup")
                    .param("provider", "imdb")
                    .param("externalId", "not-an-imdb-id"),
            ),
        ).hasStatus(400)
        assertThat(
            browser.request(
                get("/api/media/lookup")
                    .param("provider", "simkl")
                    .param("externalId", "888888888"),
            ),
        ).hasStatus(404)
    }

    @Test
    @Sql(scripts = ["/sql/media-pagination-fixture.sql"], executionPhase = Sql.ExecutionPhase.BEFORE_TEST_METHOD)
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
