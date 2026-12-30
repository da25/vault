package vault.medialibrary

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.context.jdbc.Sql
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import tools.jackson.databind.JsonNode
import java.util.UUID

private const val MOVIES = "/api/library/movies"
private const val CHARLIE = "0194b8a0-0000-7000-8000-000000000101"
private const val BRAVO = "0194b8a0-0000-7000-8000-000000000103"
private const val COPIES = "$MOVIES/$CHARLIE/copies"
private const val OWNER = "0194b8a0-0000-7000-8000-000000000001"
private const val ACCOUNT = "0194b8a0-0000-7000-8000-000000000010"

internal class LibraryQueriesTests : ApplicationIntegrationTest() {
    private val browser by lazy { Browser().apply { signIn("google-42") } }

    private fun page(path: String = MOVIES, vararg params: Pair<String, String>): JsonNode {
        val request = get(path)
        params.forEach { (name, value) -> request.param(name, value) }
        val result = browser.request(request)
        assertThat(result).withFailMessage(result.response.contentAsString).hasStatusOk()
        return json.readTree(result.response.contentAsString)
    }

    private fun JsonNode.valuesOf(field: String) = this["items"].asSequence().map { it[field].asString() }.toList()

    private fun JsonNode.titles() = valuesOf("title")

    private fun account(provider: String): String {
        val id = UUID.randomUUID()
        jdbc.update(
            """
            INSERT INTO linked_account (id, user_id, provider, external_account_id, credentials, authorization_generation)
            VALUES (?, '$OWNER', ?::service_provider, '999', E'\\x00', ?)
            """.trimIndent(),
            id,
            provider,
            UUID.randomUUID(),
        )
        if (provider == "real_debrid") {
            jdbc.update("INSERT INTO inventory_sync (account_id) VALUES (?)", id)
        }
        return id.toString()
    }

    @Test
    @Sql("/sql/library.sql")
    fun `equal quality copies seek by size then stable id and reject unrelated cursors`() {
        jdbc.update("UPDATE inventory_entry SET size_bytes = 9000 WHERE source_id = 'src-c2'")
        val first = page(COPIES, "limit" to "1")
        assertThat(first.valuesOf("name")).containsExactly("Charlie 4K")
        val cursor = first["nextCursor"].asString()
        val rest = page(COPIES, "cursor" to cursor)
        assertThat(rest.valuesOf("name")).containsExactly("Charlie Remux", "Charlie 1080p")
        assertThat(browser.request(get(MOVIES).param("cursor", cursor))).hasStatus(400)
        assertThat(browser.request(get(COPIES).param("cursor", "!"))).hasStatus(400)
    }

    @Test
    @Sql("/sql/library.sql")
    fun `movies are distinct and paginated by newest copy or title`() {
        val first = page(MOVIES, "sort" to "TITLE", "limit" to "2")
        assertThat(first.titles()).containsExactly("Alpha", "Bravo")
        assertThat(first["items"][0].propertyNames()).containsExactlyInAnyOrder(
            "id", "type", "title", "watchStatus", "logoUrl", "backdropUrl", "youtubeTrailerKey", "watched",
            "releasedDate",
            "runtimeMinutes", "genres",
        )
        assertThat(first["items"][0]["type"].asString()).isEqualTo("movie")
        val cursor = first["nextCursor"].asString()
        assertThat(browser.request(get(MOVIES).param("cursor", cursor))).hasStatus(400)
        val last = page(MOVIES, "sort" to "TITLE", "cursor" to cursor)
        assertThat(last.titles()).containsExactly("Charlie")
        assertThat(last["nextCursor"].isNull).isTrue()
        val recent = page(MOVIES, "limit" to "2")
        assertThat(recent.titles()).containsExactly("Bravo", "Alpha")
        assertThat(page(MOVIES, "cursor" to recent["nextCursor"].asString()).titles()).containsExactly("Charlie")
    }

    @Test
    @Sql("/sql/library.sql")
    fun `title ties and long unicode keys survive pagination and search is literal`() {
        val title = "映画".repeat(400) + "%_"
        jdbc.update("UPDATE media SET title = ?", title)
        val first = page(MOVIES, "sort" to "TITLE", "limit" to "1")
        val cursor = first["nextCursor"].asString()
        assertThat(cursor.length).isLessThan(100)
        val rest = page(MOVIES, "sort" to "TITLE", "cursor" to cursor)
        assertThat(rest["items"].size()).isEqualTo(2)
        assertThat(rest.valuesOf("id")).doesNotContain(first["items"][0]["id"].asString())
        assertThat(page(MOVIES, "search" to "  映画%_  ").titles()).hasSize(3)
        assertThat(page(MOVIES, "search" to "__%__").titles()).isEmpty()
    }

    @Test
    @Sql("/sql/library.sql")
    fun `selected accounts control recency and copy ordering retains blocked copies last`() {
        val second = account("real_debrid")
        jdbc.update(
            """
            UPDATE inventory_entry SET account_id = ?::uuid, added_at = '2026-02-01'
            WHERE source_id = 'src-c3'
            """.trimIndent(),
            second,
        )
        jdbc.update(
            """
            UPDATE entry_identification SET video_resolution = CASE inventory_entry.source_id
              WHEN 'src-c3' THEN '4320p' WHEN 'src-c1' THEN '2160p' END
            FROM inventory_entry WHERE inventory_entry.id = entry_id
            """.trimIndent(),
        )
        assertThat(page().titles()).containsExactly("Charlie", "Bravo", "Alpha")
        assertThat(page(MOVIES, "connectionId" to ACCOUNT).titles()).containsExactly("Bravo", "Alpha", "Charlie")
        assertThat(page(COPIES)["items"][0]["name"].asString()).isEqualTo("Charlie Remux")
        jdbc.update("UPDATE linked_account SET reauthorization_required = true WHERE id = ?::uuid", second)
        assertThat(page(MOVIES, "connectionId" to second).titles()).containsExactly("Charlie")
        val first = page(COPIES, "limit" to "2")
        assertThat(first.valuesOf("name")).containsExactly("Charlie 1080p", "Charlie 4K")
        assertThat(first["items"][0].propertyNames()).containsExactlyInAnyOrder(
            "id",
            "connectionId",
            "name",
            "sizeBytes",
            "videoResolution",
        )
        val last = page(COPIES, "cursor" to first["nextCursor"].asString())
        assertThat(last["items"].single()["connectionId"].asString()).isEqualTo(second)
        assertThat(last["nextCursor"].isNull).isTrue()
        assertThat(page("$MOVIES/$BRAVO/copies", "connectionId" to second)["items"].isEmpty).isTrue()
    }

    @Test
    @Sql("/sql/library.sql")
    fun `watched state is independent of inventory filters and only inventory accounts are eligible`() {
        val simkl = account("simkl")
        jdbc.update(
            "INSERT INTO watch_status (account_id, media_id, status) VALUES (?::uuid, '$BRAVO', 'watched')",
            simkl,
        )
        val watched = page(MOVIES, "watched" to "WATCHED", "connectionId" to ACCOUNT)
        assertThat(watched.titles()).containsExactly("Bravo")
        assertThat(watched["items"][0]["watched"].asBoolean()).isTrue()
        assertThat(page("$MOVIES/$BRAVO")["watched"].asBoolean()).isTrue()
        // Charlie is third by recency, outside a one-item page plus lookahead.
        assertThat(page(MOVIES, "search" to "Charlie", "limit" to "1").titles()).containsExactly("Charlie")
        val first = page(MOVIES, "watched" to "UNWATCHED", "limit" to "1")
        assertThat(first.titles()).containsExactly("Alpha")
        val next = page(MOVIES, "watched" to "UNWATCHED", "cursor" to first["nextCursor"].asString())
        assertThat(next.titles()).containsExactly("Charlie")

        val unwatched = page(MOVIES, "watched" to "UNWATCHED", "sort" to "TITLE")
        assertThat(unwatched.titles()).containsExactly("Alpha", "Charlie")
        assertThat(unwatched["items"].all { !it["watched"].asBoolean() }).isTrue()
        for (path in listOf(MOVIES, COPIES)) {
            assertThat(browser.request(get(path).param("connectionId", ACCOUNT, simkl))).hasStatus(404)
            assertThat(browser.request(get(path).param("connectionId", UUID.randomUUID().toString()))).hasStatus(404)
        }
        assertThat(browser.request(get("$MOVIES/${UUID.randomUUID()}"))).hasStatus(404)
    }
}
