package vault.medialibrary

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import vault.medialibrary.connection.ConnectionBusy
import vault.medialibrary.credentials.ConnectionCredentials
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

internal class ConnectionTests : ApplicationIntegrationTest() {
    @Test
    fun `connection summaries are scoped to the signed-in user and never include credentials`() {
        val first = Browser()
        val second = Browser()
        assertEquals(200, first.login(42).response.status)
        assertEquals(200, second.login(84).response.status)

        for ((browser, accountId) in listOf(first to 42L, second to 84L)) {
            val connectionId = jdbc.queryForObject(
                "SELECT id FROM debrid_connection WHERE account_id = ?",
                UUID::class.java,
                accountId,
            )!!
            val result = browser.request(get("/api/connections"))
            assertEquals(200, result.response.status)
            assertEquals(
                json.readTree("""[{"id":"$connectionId","accountId":$accountId,"provider":"real_debrid"}]"""),
                json.readTree(result.response.contentAsString),
            )
        }
    }

    @Test
    fun `caller cannot select another users connections through a query parameter`() {
        val owner = Browser()
        val stranger = Browser()
        assertEquals(200, owner.login(42).response.status)
        val otherLogin = stranger.login(84)
        assertEquals(200, otherLogin.response.status)
        val otherUserId = json.readTree(otherLogin.response.contentAsString)["id"].asString()
        val own = owner.request(get("/api/connections"))
        val attempted = owner.request(get("/api/connections").param("userId", otherUserId))
        assertEquals(200, attempted.response.status)
        assertEquals(json.readTree(own.response.contentAsString), json.readTree(attempted.response.contentAsString))
    }

    @Test
    fun `owned torrent page preserves source data without links or local inventory writes`() {
        val browser = Browser()
        assertEquals(200, browser.login().response.status)
        val id = connectionId()
        val result = browser.request(get("/api/connections/$id/torrents").param("page", "2").param("limit", "1"))
        assertEquals(200, result.response.status, result.response.contentAsString)
        val body = json.readTree(result.response.contentAsString)
        assertEquals(3, body["totalCount"].asInt())
        assertEquals(1, body["entries"].size())
        assertEquals("42-torrent-2", body["entries"][0]["id"].asString())
        assertEquals("原始 Title 2 (2025)", body["entries"][0]["filename"].asString())
        assertEquals(7577983069L, body["entries"][0]["bytes"].asLong())
        assertFalse(result.response.contentAsString.contains("links"))
        assertFalse(result.response.contentAsString.contains("private.example"))
        assertEquals(1, provider.torrentCalls.get())
        assertEquals(0, provider.refreshCalls.get())
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM media", Int::class.java))
        val empty = browser.request(get("/api/connections/$id/torrents").param("page", "4").param("limit", "1"))
        assertEquals(200, empty.response.status)
        assertEquals(0, json.readTree(empty.response.contentAsString)["entries"].size())
    }

    @Test
    fun `torrent access checks ownership and pagination before any provider call`() {
        val owner = Browser()
        val stranger = Browser()
        assertEquals(200, owner.login(42).response.status)
        val id = connectionId(42)
        assertEquals(200, stranger.login(84).response.status)
        assertEquals(404, stranger.request(get("/api/connections/$id/torrents")).response.status)
        assertEquals(404, owner.request(get("/api/connections/${UUID.randomUUID()}/torrents")).response.status)
        assertEquals(401, mvc.perform(get("/api/connections/$id/torrents")).andReturn().response.status)
        for ((name, value) in listOf("page" to "0", "limit" to "0", "limit" to "5001", "page" to "bad")) {
            assertEquals(400, owner.request(get("/api/connections/$id/torrents").param(name, value)).response.status)
        }
        assertEquals(0, provider.torrentCalls.get())
        assertEquals(0, provider.refreshCalls.get())
    }

    @Test
    fun `expired credentials refresh once and persist rotated tokens encrypted`() {
        val browser = Browser()
        assertEquals(200, browser.login().response.status)
        val id = connectionId()
        val old = expireConnection(id)
        assertEquals(200, browser.request(get("/api/connections/$id/torrents")).response.status)
        val ciphertext = jdbc.queryForObject(
            "SELECT credentials FROM debrid_connection WHERE id = ?",
            ByteArray::class.java,
            id,
        )!!
        val refreshed = codec.decode(ciphertext, ConnectionCredentials::class.java)
        assertNotEquals(old.tokens.accessToken, refreshed.tokens.accessToken)
        assertNotEquals(old.tokens.refreshToken, refreshed.tokens.refreshToken)
        assertTrue(refreshed.expiresAt.isAfter(java.time.Instant.now()))
        assertFalse(ciphertext.toString(Charsets.UTF_8).contains(refreshed.tokens.accessToken))
        assertEquals(1, provider.refreshCalls.get())
        assertEquals(200, browser.request(get("/api/connections/$id/torrents")).response.status)
        assertEquals(1, provider.refreshCalls.get())
        assertNull(connections.findOwned(localUserId(), id)!!.refreshLeaseId)
    }

    @Test
    fun `early token rejection refreshes once and a second rejection requires reauthorization`() {
        val browser = Browser()
        assertEquals(200, browser.login().response.status)
        val id = connectionId()
        provider.rejectedAccessTokens += connectionCredentials(id).tokens.accessToken
        assertEquals(200, browser.request(get("/api/connections/$id/torrents")).response.status)
        assertEquals(1, provider.refreshCalls.get())
        assertEquals(2, provider.torrentCalls.get())
        provider.rejectAllAccess = true
        val failure = browser.request(get("/api/connections/$id/torrents"))
        assertEquals(409, failure.response.status)
        assertEquals(
            "urn:media-library:connection-reauthorization-required",
            json.readTree(failure.response.contentAsString)["type"].asString(),
        )
        assertEquals(2, provider.refreshCalls.get())
        assertEquals(4, provider.torrentCalls.get())
        assertFalse(failure.response.contentAsString.contains("PRIVATE_TORRENT_BODY"))
    }

    @Test
    fun `refresh failures release the lease retain credentials and sanitize upstream details`() {
        val browser = Browser()
        assertEquals(200, browser.login().response.status)
        val id = connectionId()
        expireConnection(id)
        val original = connections.findOwned(localUserId(), id)!!.credentials!!
        for ((upstream, expected) in listOf(503 to 502, 400 to 409, 401 to 409, 403 to 409)) {
            provider.refreshStatus = upstream
            val failure = browser.request(get("/api/connections/$id/torrents"))
            assertEquals(expected, failure.response.status, failure.response.contentAsString)
            assertFalse(failure.response.contentAsString.contains("PRIVATE_REFRESH_BODY"))
            val row = connections.findOwned(localUserId(), id)!!
            assertContentEquals(original, row.credentials)
            assertNull(row.refreshLeaseId)
        }
        provider.refreshStatus = 200
        assertEquals(200, browser.request(get("/api/connections/$id/torrents")).response.status)
    }

    @Test
    fun `torrent provider failures and invalid rows do not trigger refresh or leak bodies`() {
        val browser = Browser()
        assertEquals(200, browser.login().response.status)
        val id = connectionId()
        provider.torrentStatus = 503
        val failure = browser.request(get("/api/connections/$id/torrents"))
        assertEquals(502, failure.response.status)
        assertFalse(failure.response.contentAsString.contains("PRIVATE_TORRENT_BODY"))
        provider.torrentStatus = 200
        provider.invalidTorrent = true
        assertEquals(502, browser.request(get("/api/connections/$id/torrents")).response.status)
        assertEquals(0, provider.refreshCalls.get())
    }

    @Test
    fun `refresh leases admit one caller and fence expired claims and reauthorization`() {
        val browser = Browser()
        assertEquals(200, browser.login().response.status)
        val id = connectionId()
        expireConnection(id)
        val row = connections.findOwned(localUserId(), id)!!
        val claim = Executors.newFixedThreadPool(4).use { executor ->
            val claims = (1..8).map {
                executor.submit<vault.medialibrary.jooq.tables.records.DebridConnectionRecord?> {
                    connections.claimRefresh(row)
                }
            }.mapNotNull { it.get() }
            assertEquals(1, claims.size)
            claims.single()
        }
        val busy = browser.request(get("/api/connections/$id/torrents"))
        assertEquals(409, busy.response.status)
        assertEquals("1", busy.response.getHeader("Retry-After"))
        assertEquals(
            "urn:media-library:connection-busy",
            json.readTree(busy.response.contentAsString)["type"].asString(),
        )
        assertEquals(0, provider.refreshCalls.get())
        jdbc.update(
            """
            UPDATE debrid_connection
            SET refresh_lease_until = CURRENT_TIMESTAMP - INTERVAL '1 second'
            WHERE id = ?
            """,
            id,
        )
        val newer = connections.claimRefresh(row)!!
        assertNotEquals(claim.refreshLeaseId, newer.refreshLeaseId)
        assertFailsWith<ConnectionBusy> { connections.saveRefreshed(claim, row.credentials!!) }
        connections.releaseRefresh(claim)
        assertEquals(newer.refreshLeaseId, connections.findOwned(localUserId(), id)!!.refreshLeaseId)
        // A concurrent sign-in changes the ciphertext without changing the connection ID.
        val replacement = codec.encode(connectionCredentials(id))
        jdbc.update("UPDATE debrid_connection SET credentials = ? WHERE id = ?", replacement, id)
        assertFailsWith<ConnectionBusy> { connections.saveRefreshed(newer, row.credentials!!) }
        assertContentEquals(replacement, connections.findOwned(localUserId(), id)!!.credentials)
        connections.releaseRefresh(newer)
    }

    @Test
    fun `saved connection logs never include tokens private titles or upstream bodies`() {
        val logger = LoggerFactory.getLogger(
            vault.medialibrary.connection.ConnectionTorrentsService::class.java,
        ) as Logger
        val previousLevel = logger.level
        logger.level = Level.INFO
        val capture = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(capture)
        try {
            val browser = Browser()
            assertEquals(200, browser.login().response.status)
            val id = connectionId()
            val old = expireConnection(id)
            provider.refreshStatus = 503
            assertEquals(502, browser.request(get("/api/connections/$id/torrents")).response.status)
            provider.refreshStatus = 200
            assertEquals(200, browser.request(get("/api/connections/$id/torrents")).response.status)
            val current = connectionCredentials(id)
            assertTrue(capture.list.any { it.message == "Real-Debrid credential refresh failed" })
            assertTrue(capture.list.any { it.message == "Real-Debrid credentials refreshed" })
            assertTrue(capture.list.any { it.message == "Real-Debrid torrent page read" })
            val output = capture.list.joinToString { "${it.formattedMessage} ${it.keyValuePairs}" }
            for (secret in listOf(
                old.tokens.accessToken,
                old.tokens.refreshToken,
                old.client.clientSecret,
                current.tokens.accessToken,
                current.tokens.refreshToken,
                "PRIVATE_REFRESH_BODY",
                "原始",
                "private.example.invalid",
            )) {
                assertFalse(output.contains(secret), "Sensitive value leaked into connection events")
            }
            assertTrue(capture.list.all { it.throwableProxy == null })
        } finally {
            logger.detachAppender(capture)
            capture.stop()
            logger.level = previousLevel
        }
    }

    @Test
    fun `declarative REST client preserves global redirect policy`() {
        val browser = Browser()
        assertEquals(200, browser.login().response.status)
        provider.redirectTorrents = true
        val failure = browser.request(get("/api/connections/${connectionId()}/torrents"))
        assertEquals(502, failure.response.status)
        assertEquals(0, provider.redirectCalls.get())
    }

    @Test
    fun `missing total count is allowed while invalid counts are provider failures`() {
        val browser = Browser()
        assertEquals(200, browser.login().response.status)
        val path = "/api/connections/${connectionId()}/torrents"
        provider.totalCountHeader = null
        val unknown = browser.request(get(path))
        assertEquals(200, unknown.response.status)
        assertTrue(json.readTree(unknown.response.contentAsString)["totalCount"].isNull)
        for (invalid in listOf("not-a-number", "-1")) {
            provider.totalCountHeader = invalid
            assertEquals(502, browser.request(get(path)).response.status)
        }
    }

    @Test
    fun `stored credentials retain their pre-refactor JSON field names`() {
        val expiry = "2026-01-01T00:00:00Z"
        val original = mapOf(
            "client" to mapOf("client_id" to "synthetic-client", "client_secret" to "synthetic-secret"),
            "tokens" to mapOf(
                "access_token" to "synthetic-access",
                "refresh_token" to "synthetic-refresh",
                "expires_in" to 3600,
                "token_type" to "Bearer",
            ),
            "expiresAt" to expiry,
        )
        val restored = codec.decode(
            codec.encode(original),
            vault.medialibrary.credentials.ConnectionCredentials::class.java,
        )
        assertEquals("synthetic-client", restored.client.clientId)
        assertEquals("synthetic-access", restored.tokens.accessToken)
        assertEquals(java.time.Instant.parse(expiry), restored.expiresAt)
        val encoded = codec.decode(codec.encode(restored), tools.jackson.databind.JsonNode::class.java)
        assertEquals("synthetic-client", encoded["client"]["client_id"].asString())
        assertFalse(encoded.has("@class"))
    }
}
