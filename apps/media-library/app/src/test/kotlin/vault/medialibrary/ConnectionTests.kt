package vault.medialibrary

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.queryForObject
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.web.client.RestClientException
import tools.jackson.databind.JsonNode
import vault.medialibrary.connection.ConnectionBusy
import vault.medialibrary.connection.ConnectionNotFound
import vault.medialibrary.connection.ConnectionReauthorizationRequired
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.jooq.tables.records.ServiceConnectionRecord
import vault.medialibrary.provider.realdebrid.RealDebridCredentials
import vault.medialibrary.provider.realdebrid.RealDebridFailure
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.test.assertFailsWith

internal class ConnectionTests : ApplicationIntegrationTest() {
    @Test
    fun `connection summaries are scoped to the signed-in user and never include credentials`() {
        val first = Browser()
        val second = Browser()
        assertThat(first.login(42)).hasStatus(200)
        assertThat(second.login(84)).hasStatus(200)

        for ((browser, accountId) in listOf(first to 42L, second to 84L)) {
            val connectionId = connectionIdForUser(browser.user!!.id, accountId)
            val result = browser.request(get("/api/connections"))
            assertThat(result).hasStatus(200)
            assertThat(
                json.readTree(result.response.contentAsString),
            ).isEqualTo(
                json.readTree("""[{"id":"$connectionId","externalAccountId":"$accountId","provider":"real_debrid"}]"""),
            )
        }
    }

    @Test
    fun `caller cannot select another users connections through a query parameter`() {
        val owner = Browser()
        val stranger = Browser()
        assertThat(owner.login(42)).hasStatus(200)
        assertThat(stranger.login(84)).hasStatus(200)
        val otherUserId = stranger.user!!.id.toString()
        val own = owner.request(get("/api/connections"))
        val attempted = owner.request(get("/api/connections").param("userId", otherUserId))
        assertThat(attempted).hasStatus(200)
        assertThat(
            json.readTree(attempted.response.contentAsString),
        ).isEqualTo(json.readTree(own.response.contentAsString))
    }

    @Test
    fun `owned torrent page preserves source data without local inventory writes`() {
        val browser = Browser()
        assertThat(browser.login()).hasStatus(200)
        val userId = browser.user!!.id
        val id = connectionId()
        val page = torrents.torrents(userId, id, page = 2, limit = 1)
        assertThat(page.totalCount).isEqualTo(3)
        assertThat(page.entries).hasSize(1)
        assertThat(page.entries[0].id).isEqualTo("42-torrent-2")
        assertThat(page.entries[0].filename).isEqualTo("原始 Title 2 (2025)")
        assertThat(page.entries[0].bytes).isEqualTo(7577983069L)
        assertThat(provider.torrentCalls.get()).isEqualTo(1)
        assertThat(provider.refreshCalls.get()).isEqualTo(0)
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM media")).isEqualTo(0)
        val empty = torrents.torrents(userId, id, page = 4, limit = 1)
        assertThat(empty.entries).isEmpty()
    }

    @Test
    fun `torrent service checks ownership and pagination before any provider call`() {
        val owner = Browser()
        val stranger = Browser()
        assertThat(owner.login(42)).hasStatus(200)
        val id = connectionId(42)
        assertThat(stranger.login(84)).hasStatus(200)
        assertFailsWith<ConnectionNotFound> { torrents.torrents(stranger.user!!.id, id, page = 1, limit = 100) }
        assertFailsWith<ConnectionNotFound> {
            torrents.torrents(owner.user!!.id, UUID.randomUUID(), page = 1, limit = 100)
        }
        assertFailsWith<IllegalArgumentException> { torrents.torrents(owner.user!!.id, id, page = 0, limit = 100) }
        assertFailsWith<IllegalArgumentException> { torrents.torrents(owner.user!!.id, id, page = 1, limit = 0) }
        assertFailsWith<IllegalArgumentException> { torrents.torrents(owner.user!!.id, id, page = 1, limit = 5001) }
        assertThat(provider.torrentCalls.get()).isEqualTo(0)
        assertThat(provider.refreshCalls.get()).isEqualTo(0)
    }

    @Test
    fun `expired credentials refresh once and persist rotated tokens encrypted`() {
        val browser = Browser()
        assertThat(browser.login()).hasStatus(200)
        val userId = browser.user!!.id
        val id = connectionId()
        val old = expireConnection(id)
        assertThat(torrents.torrents(userId, id, page = 1, limit = 100).entries).hasSize(3)
        val ciphertext =
            jdbc.queryForObject<ByteArray>(
                "SELECT credentials FROM service_connection WHERE id = ?",
                id,
            )!!
        val refreshed = codec.decode(ciphertext, RealDebridCredentials::class.java)
        assertThat(refreshed.tokens.accessToken).isNotEqualTo(old.tokens.accessToken)
        assertThat(refreshed.tokens.refreshToken).isNotEqualTo(old.tokens.refreshToken)
        assertThat(refreshed.expiresAt.isAfter(Instant.now())).isTrue()
        assertThat(ciphertext.toString(Charsets.UTF_8).contains(refreshed.tokens.accessToken)).isFalse()
        assertThat(provider.refreshCalls.get()).isEqualTo(1)
        assertThat(torrents.torrents(userId, id, page = 1, limit = 100).entries).hasSize(3)
        assertThat(provider.refreshCalls.get()).isEqualTo(1)
        assertThat(connections.findOwned(userId, id)!!.refreshLeaseId).isNull()
    }

    @Test
    fun `early token rejection refreshes once and a second rejection requires reauthorization`() {
        val browser = Browser()
        assertThat(browser.login()).hasStatus(200)
        val userId = browser.user!!.id
        val id = connectionId()
        provider.rejectedAccessTokens += connectionCredentials(id).tokens.accessToken
        assertThat(torrents.torrents(userId, id, page = 1, limit = 100).entries).hasSize(3)
        assertThat(provider.refreshCalls.get()).isEqualTo(1)
        assertThat(provider.torrentCalls.get()).isEqualTo(2)
        provider.rejectAllAccess = true
        assertFailsWith<ConnectionReauthorizationRequired> {
            torrents.torrents(userId, id, page = 1, limit = 100)
        }
        assertThat(provider.refreshCalls.get()).isEqualTo(2)
        assertThat(provider.torrentCalls.get()).isEqualTo(4)
    }

    @Test
    fun `refresh failures release the lease and retain credentials`() {
        val browser = Browser()
        assertThat(browser.login()).hasStatus(200)
        val userId = browser.user!!.id
        val id = connectionId()
        expireConnection(id)
        val original = connections.findOwned(userId, id)!!.credentials!!
        for (upstream in listOf(503, 429)) {
            provider.refreshStatus = upstream
            assertFailsWith<RestClientException> { torrents.torrents(userId, id, page = 1, limit = 100) }
            val row = connections.findOwned(userId, id)!!
            assertThat(row.credentials).isEqualTo(original)
            assertThat(row.refreshLeaseId).isNull()
        }
        for (upstream in listOf(400, 401, 403)) {
            provider.refreshStatus = upstream
            assertFailsWith<ConnectionReauthorizationRequired> {
                torrents.torrents(userId, id, page = 1, limit = 100)
            }
            val row = connections.findOwned(userId, id)!!
            assertThat(row.credentials).isEqualTo(original)
            assertThat(row.refreshLeaseId).isNull()
        }
        provider.refreshStatus = 200
        assertThat(torrents.torrents(userId, id, page = 1, limit = 100).entries).hasSize(3)
    }

    @Test
    fun `torrent provider failures and invalid rows do not trigger refresh`() {
        val browser = Browser()
        assertThat(browser.login()).hasStatus(200)
        val userId = browser.user!!.id
        val id = connectionId()
        provider.torrentStatus = 503
        assertFailsWith<RestClientException> { torrents.torrents(userId, id, page = 1, limit = 100) }
        provider.torrentStatus = 200
        provider.invalidTorrent = true
        assertFailsWith<RealDebridFailure> { torrents.torrents(userId, id, page = 1, limit = 100) }
        assertThat(provider.refreshCalls.get()).isEqualTo(0)
    }

    @Test
    fun `refresh leases admit one caller and fence expired claims and reauthorization`() {
        val browser = Browser()
        assertThat(browser.login()).hasStatus(200)
        val userId = browser.user!!.id
        val id = connectionId()
        expireConnection(id)
        val row = connections.findOwned(userId, id)!!
        val claim =
            Executors.newFixedThreadPool(4).use { executor ->
                val claims =
                    (1..8)
                        .map {
                            executor.submit<ServiceConnectionRecord?> {
                                connections.claimRefresh(row)
                            }
                        }.mapNotNull { it.get() }
                assertThat(claims.size).isEqualTo(1)
                claims.single()
            }
        assertFailsWith<ConnectionBusy> { torrents.torrents(userId, id, page = 1, limit = 100) }
        assertThat(provider.refreshCalls.get()).isEqualTo(0)
        jdbc.update(
            """
            UPDATE service_connection
            SET refresh_lease_until = CURRENT_TIMESTAMP - INTERVAL '1 second'
            WHERE id = ?
            """,
            id,
        )
        val newer = connections.claimRefresh(row)!!
        assertThat(newer.refreshLeaseId).isNotEqualTo(claim.refreshLeaseId)
        assertFailsWith<ConnectionBusy> { connections.saveRefreshed(claim, row.credentials!!) }
        connections.releaseRefresh(claim)
        assertThat(connections.findOwned(userId, id)!!.refreshLeaseId).isEqualTo(newer.refreshLeaseId)
        // A concurrent reauthorization changes the ciphertext without changing the connection ID.
        val replacement = codec.encode(connectionCredentials(id))
        jdbc.update("UPDATE service_connection SET credentials = ? WHERE id = ?", replacement, id)
        assertFailsWith<ConnectionBusy> { connections.saveRefreshed(newer, row.credentials!!) }
        assertThat(connections.findOwned(userId, id)!!.credentials).isEqualTo(replacement)
        connections.releaseRefresh(newer)
    }

    @Test
    fun `saved connection logs never include tokens private titles or upstream bodies`() {
        withCapturedLogs("vault.medialibrary.connection") { events ->
            val browser = Browser()
            assertThat(browser.login()).hasStatus(200)
            val userId = browser.user!!.id
            val id = connectionId()
            val old = expireConnection(id)
            provider.refreshStatus = 503
            assertFailsWith<RestClientException> { torrents.torrents(userId, id, page = 1, limit = 100) }
            provider.refreshStatus = 200
            assertThat(torrents.torrents(userId, id, page = 1, limit = 100).entries).hasSize(3)
            val current = connectionCredentials(id)
            assertThat(events.map { it.message }).contains(
                "Real-Debrid credential refresh failed",
                "Real-Debrid credentials refreshed",
                "Real-Debrid torrent page read",
            )
            val output = events.joinToString { "${it.formattedMessage} ${it.keyValuePairs}" }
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
                assertThat(
                    output.contains(secret),
                ).withFailMessage("Sensitive value leaked into connection events").isFalse()
            }
            assertThat(events).allSatisfy { assertThat(it.throwableProxy).isNull() }
        }
    }

    @Test
    fun `declarative REST client preserves global redirect policy`() {
        val browser = Browser()
        assertThat(browser.login()).hasStatus(200)
        provider.redirectTorrents = true
        assertFailsWith<RestClientException> {
            torrents.torrents(
                browser.user!!.id,
                connectionId(),
                page = 1,
                limit = 100,
            )
        }
        assertThat(provider.redirectCalls.get()).isEqualTo(0)
    }

    @Test
    fun `missing total count is allowed while invalid counts are provider failures`() {
        val browser = Browser()
        assertThat(browser.login()).hasStatus(200)
        val userId = browser.user!!.id
        val id = connectionId()
        provider.totalCountHeader = null
        val unknown = torrents.torrents(userId, id, page = 1, limit = 100)
        assertThat(unknown.totalCount).isNull()
        for (invalid in listOf("not-a-number", "-1")) {
            provider.totalCountHeader = invalid
            assertFailsWith<RealDebridFailure> { torrents.torrents(userId, id, page = 1, limit = 100) }
        }
    }

    @Test
    fun `encrypted credentials use typed provider JSON without class metadata`() {
        val expiry = "2026-01-01T00:00:00Z"
        val original =
            mapOf(
                "client" to mapOf("client_id" to "synthetic-client", "client_secret" to "synthetic-secret"),
                "tokens" to
                    mapOf(
                        "access_token" to "synthetic-access",
                        "refresh_token" to "synthetic-refresh",
                        "expires_in" to 3600,
                        "token_type" to "Bearer",
                    ),
                "expiresAt" to expiry,
            )
        val restored =
            codec.decode(
                codec.encode(original),
                RealDebridCredentials::class.java,
            )
        assertThat(restored.client.clientId).isEqualTo("synthetic-client")
        assertThat(restored.tokens.accessToken).isEqualTo("synthetic-access")
        assertThat(restored.expiresAt).isEqualTo(Instant.parse(expiry))
        val encoded = codec.decode(codec.encode(restored), JsonNode::class.java)
        assertThat(encoded["client"]["client_id"].asString()).isEqualTo("synthetic-client")
        assertThat(encoded.has("@class")).isFalse()
    }
}
