package vault.medialibrary

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.jdbc.core.queryForObject
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import java.util.UUID

internal class MultipleConnectionTests : ApplicationIntegrationTest() {
    @Test
    fun `connecting another account preserves the app identity profile and authenticated session`() {
        val browser = Browser()
        val first = browser.signIn("google-42")
        assertThat(browser.connect(42)).hasStatus(200)
        val originalSession = browser.cookie!!.value
        val added = browser.connect(84)
        assertThat(added).withFailMessage(added.response.contentAsString).hasStatus(200)
        val addedConnId = json.readTree(added.response.contentAsString)["connectionId"].asString()
        val connBody = json.readTree(browser.request(get("/api/connections/$addedConnId")).response.contentAsString)
        assertThat(connBody["externalAccountId"].asString()).isEqualTo("84")
        assertThat(browser.cookie!!.value).isEqualTo(originalSession)
        val me = json.readTree(browser.request(get("/api/me")).response.contentAsString)
        assertThat(me["id"].asString()).isEqualTo(first.id.toString())
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM app_user")).isEqualTo(1)
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM login_identity")).isEqualTo(1)
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM service_connection")).isEqualTo(2)
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM debrid_connection")).isEqualTo(2)
        assertThat(torrents.torrents(first.id, connectionIdForUser(first.id, 84), page = 1, limit = 100).entries)
            .hasSize(3)
    }

    @Test
    fun `app identity and session survive disconnecting every external service account`() {
        val browser = Browser()
        val user = browser.signIn("google-42")
        assertThat(browser.connect(42)).hasStatus(200)
        assertThat(browser.connect(84)).hasStatus(200)
        browser.csrf()
        for (id in listOf(connectionIdForUser(user.id, 42), connectionIdForUser(user.id, 84))) {
            assertThat(browser.request(delete("/api/connections/$id"))).hasStatus(204)
        }
        val current = browser.request(get("/api/me"))
        assertThat(current).hasStatusOk()
        assertThat(json.readTree(current.response.contentAsString)["id"].asString()).isEqualTo(user.id.toString())
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM service_connection")).isZero()
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM login_identity")).isEqualTo(1)
    }

    @Test
    fun `multiple app users can independently connect the same external Real-Debrid account`() {
        val first = Browser()
        val firstUser = first.signIn("google-1")
        assertThat(first.connect(84)).hasStatus(200)
        val firstConn = connectionIdForUser(firstUser.id, 84)
        val firstEncrypted =
            jdbc.queryForObject<ByteArray>(
                "SELECT credentials FROM service_connection WHERE id = ?",
                firstConn,
            )

        val second = Browser()
        val secondUser = second.signIn("google-2")
        val linked = second.connect(84)
        assertThat(linked).withFailMessage(linked.response.contentAsString).hasStatus(200)
        val secondConn = connectionIdForUser(secondUser.id, 84)
        assertThat(secondConn).isNotEqualTo(firstConn)
        assertThat(
            jdbc.queryForObject<ByteArray>(
                "SELECT credentials FROM service_connection WHERE id = ?",
                firstConn,
            ),
        ).isEqualTo(firstEncrypted)
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM service_connection")).isEqualTo(2)
        // Neither user can disconnect the other's connection.
        second.csrf()
        assertThat(second.request(delete("/api/connections/$firstConn"))).hasStatus(404)
    }

    @Test
    fun `connection authorization requires authentication CSRF and a user-owned attempt`() {
        val body = """{"provider":"real_debrid"}"""
        val anonymous =
            mvc.perform(
                post("/api/connection-authorizations")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body)
                    .with(csrf()),
            )
        assertThat(anonymous).hasStatus(401)
        val browser = Browser()
        browser.signIn("google-42")
        assertThat(
            browser.request(
                post("/api/connection-authorizations").contentType(MediaType.APPLICATION_JSON).content(body),
                csrf = false,
            ),
        ).hasStatus(403)
        browser.csrf()
        assertThat(
            browser.request(post("/api/connection-authorizations/${UUID.randomUUID()}/complete")),
        ).hasStatus(410)
        val started =
            browser.request(
                post("/api/connection-authorizations").contentType(MediaType.APPLICATION_JSON).content(body),
            )
        assertThat(started).hasStatus(201)
        val attemptId = json.readTree(started.response.contentAsString)["id"].asString()
        val stranger = Browser()
        stranger.signIn("google-84")
        stranger.csrf()
        assertThat(
            stranger.request(post("/api/connection-authorizations/$attemptId/complete")),
        ).hasStatus(410)
    }

    @Test
    fun `disconnect is private and cascades only that connections inventory and scan state`() {
        val browser = Browser()
        val user = browser.signIn("google-42")
        assertThat(browser.connect(42)).hasStatus(200)
        assertThat(browser.connect(84)).hasStatus(200)
        val id = connectionIdForUser(user.id, 84)
        jdbc.update(
            """
            INSERT INTO debrid_entry (connection_id, source_id, name, hash, size_bytes, status, added_at)
            VALUES (?, 'entry', 'Exact source title', 'hash', 1, 'downloaded', CURRENT_TIMESTAMP)
            """,
            id,
        )
        val anonymous = Browser()
        anonymous.csrf()
        assertThat(anonymous.request(delete("/api/connections/$id"))).hasStatus(401)
        assertThat(browser.request(delete("/api/connections/$id"))).hasStatus(204)
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM service_connection")).isEqualTo(1)
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM debrid_connection")).isEqualTo(1)
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM debrid_entry")).isEqualTo(0)
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM login_identity")).isEqualTo(1)
        assertThat(browser.request(get("/api/me"))).hasStatus(200)
        assertThat(browser.request(delete("/api/connections/${UUID.randomUUID()}"))).hasStatus(404)
    }
}
