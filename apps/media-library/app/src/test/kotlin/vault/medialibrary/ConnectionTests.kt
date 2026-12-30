package vault.medialibrary

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.jdbc.core.queryForObject
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.web.client.RestClientException
import tools.jackson.databind.JsonNode
import vault.medialibrary.connection.AccountDisconnectionService
import vault.medialibrary.connection.AccountLimitException
import vault.medialibrary.connection.ConnectionBusyException
import vault.medialibrary.connection.ConnectionNotFoundException
import vault.medialibrary.connection.ConnectionReauthorizationRequiredException
import vault.medialibrary.connection.LinkedAccount
import vault.medialibrary.connection.ProviderConnectionRevoker
import vault.medialibrary.connection.provider.ServiceProviderSchemaVerifier
import vault.medialibrary.crypto.EncryptionContext
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.realdebrid.RealDebridCredentials
import vault.medialibrary.realdebrid.client.RealDebridException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.test.assertFailsWith

@TestPropertySource(properties = ["app.simkl.client-id="])
internal class ConnectionTests : ApplicationIntegrationTest() {
    @Autowired
    private lateinit var providerSchemaVerifier: ServiceProviderSchemaVerifier

    @Test
    fun `disconnect cannot delete a replacement grant issued during remote revocation`() {
        val owner = Browser().signIn().id
        val id = connections.linkAccount(ServiceProvider.simkl, owner, "first", byteArrayOf(1))
        val replacement = byteArrayOf(2)
        val revoker = object : ProviderConnectionRevoker {
            override val provider = ServiceProvider.simkl

            override fun revoke(account: LinkedAccount) {
                assertThat(account.id).isEqualTo(id)
                connections.linkAccount(provider, owner, account.externalAccountId, replacement)
            }
        }
        val service = AccountDisconnectionService(connections, listOf(revoker))

        assertFailsWith<ConnectionNotFoundException> { service.disconnect(owner, id) }
        assertThat(connections.findOwned(owner, id)?.credentials).isEqualTo(replacement)
    }

    @Test
    fun `an unconfigured service leaves saved links readable and locally removable`() {
        val browser = Browser()
        val owner = browser.signIn().id
        browser.csrf()
        val id = connections.linkAccount(ServiceProvider.simkl, owner, "saved", byteArrayOf(1))
        val providers = browser.request(get("/api/providers"))
        assertThat(providers).hasStatus(200)
        assertThat(providers.response.contentAsString).doesNotContain("simkl")
        assertThat(browser.request(get("/api/connections/$id"))).hasStatusOk()
        assertThat(browser.request(get("/api/watchlist"))).hasStatusOk()
        val refresh = browser.request(post("/api/watchlist/refresh").param("force", "true"))
        assertThat(refresh).hasStatus(503)
        assertThat(json.readTree(refresh.response.contentAsString)["type"].asString())
            .isEqualTo("urn:media-library:provider-not-configured")
        val details = browser.request(
            post("/api/watchlist/details")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"ids":["00000000-0000-0000-0000-000000000123"]}"""),
        )
        assertThat(details).hasStatus(503)
        assertThat(connections.findOwned(owner, id)?.reauthorizationRequired).isFalse()
        assertThat(browser.request(delete("/api/connections/$id"))).hasStatus(204)
        assertThat(connections.findOwned(owner, id)).isNull()
    }

    @Test
    fun `single watchlist account per user allows reauthorization and multiple inventory accounts`() {
        val browser = Browser()
        val owner = browser.signIn().id
        val other = Browser().signIn("other").id
        fun link(user: UUID, externalId: String) =
            connections.linkAccount(ServiceProvider.simkl, user, externalId, byteArrayOf(1))

        val original = link(owner, "first")
        assertThat(link(owner, "first")).isEqualTo(original)
        assertFailsWith<AccountLimitException> { link(owner, "second") }
        assertThat(link(other, "second")).isNotEqualTo(original)
        assertThat(connections.findSingleAccount(owner, ServiceProvider.simkl)?.id).isEqualTo(original)
        assertThat(browser.connect(42)).hasStatus(200)
        assertThat(browser.connect(84)).hasStatus(200)
        assertThat(connections.listSummaries(owner)).hasSize(3)
        val read = browser.request(get("/api/watchlist"))
        assertThat(read).hasStatus(200)
        assertThat(json.readTree(read.response.contentAsString)["state"].asString()).isEqualTo("PENDING")
        assertThat(connections.findOwned(owner, original)?.reauthorizationRequired).isFalse()
        assertThat(
            browser.request(
                post("/api/connection-authorizations")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"provider":"simkl"}"""),
            ),
        ).hasStatus(409)
    }

    @Test
    fun `batch requests reject null identifiers before invoking services`() {
        val browser = Browser()
        browser.login(42)
        for ((path, field) in listOf("/api/watchlist/details" to "ids", "/api/syncs" to "connectionIds")) {
            val result = browser.request(
                post(path)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"$field":[null]}"""),
            )
            assertThat(result).hasStatus(400)
        }
    }

    @Test
    fun `copied credentials cannot authorize a second account`() {
        val browser = Browser()
        assertThat(browser.login(42)).hasStatus(200)
        val user = browser.user!!.id
        assertThat(browser.connect(84)).hasStatus(200)
        val target = connectionIdForUser(user, 84)
        jdbc.update(
            "UPDATE linked_account SET credentials = (SELECT credentials FROM linked_account WHERE id = ?) WHERE id = ?",
            connectionIdForUser(user, 42),
            target,
        )

        assertFailsWith<ConnectionReauthorizationRequiredException> {
            torrents.listPage(user, target, page = 1, limit = 100)
        }
        assertThat(provider.torrentCalls.get()).isZero()
        assertThat(provider.refreshCalls.get()).isZero()
        assertThat(connections.findOwned(user, target)!!.reauthorizationRequired).isTrue()
    }

    @Test
    fun `service provider database enum matches Kotlin ServiceProvider entries`() {
        providerSchemaVerifier.verify()
    }

    @Test
    fun `adversarial API inputs are rejected at the controller boundary`() {
        val browser = Browser()
        assertThat(browser.login(42)).hasStatus(200)

        assertThat(
            browser.request(
                post("/api/connection-authorizations")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"provider":"unknown_provider"}"""),
            ),
        ).hasStatus(400)

        assertThat(
            browser.request(
                post("/api/syncs")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"connectionIds":[]}"""),
            ),
        ).hasStatus(400)

        assertThat(browser.request(get("/api/library/movies").param("type", "tv"))).hasStatus(400)
        assertThat(browser.request(get("/api/library/movies").param("limit", "0"))).hasStatus(400)
        assertThat(browser.request(get("/api/library/movies").param("limit", "101"))).hasStatus(400)
        assertThat(browser.request(get("/api/connections/not-a-uuid"))).hasStatus(400)
    }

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
                json.readTree(
                    """{"items":[{"id":"$connectionId","externalAccountId":"$accountId","provider":"real_debrid","status":"ACTIVE","lastSyncedAt":null,"accountUrl":"https://real-debrid.com/account"}]}""",
                ),
            )
            val single = browser.request(get("/api/connections/$connectionId"))
            assertThat(single).hasStatus(200)
            assertThat(
                json.readTree(single.response.contentAsString)["id"].asString(),
            ).isEqualTo(connectionId.toString())
            val providers = browser.request(get("/api/providers"))
            assertThat(providers).hasStatus(200)
            val firstProvider = json.readTree(providers.response.contentAsString)["items"][0]
            assertThat(firstProvider["id"].asString()).isEqualTo("real_debrid")
            val logoUrl = firstProvider["logoUrl"].asString()
            assertThat(logoUrl).isEqualTo("/api/providers/real_debrid/logo")
            val logo = browser.request(get(logoUrl))
            assertThat(logo).hasStatus(200)
            assertThat(logo.response.contentType).startsWith("image/svg+xml")
            assertThat(logo.response.contentAsString).contains("<svg")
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
        val page = torrents.listPage(userId, id, page = 2, limit = 1)
        assertThat(page.totalCount).isEqualTo(3)
        assertThat(page.entries).hasSize(1)
        assertThat(page.entries[0].sourceId).isEqualTo("42-torrent-2")
        assertThat(page.entries[0].name).isEqualTo("原始 Title 2 (2025)")
        assertThat(page.entries[0].sizeBytes).isEqualTo(7577983069L)
        assertThat(provider.torrentCalls.get()).isEqualTo(1)
        assertThat(provider.refreshCalls.get()).isEqualTo(0)
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM media")).isEqualTo(0)
        val empty = torrents.listPage(userId, id, page = 4, limit = 1)
        assertThat(empty.entries).isEmpty()
    }

    @Test
    fun `torrent service checks ownership and pagination before any provider call`() {
        val owner = Browser()
        val stranger = Browser()
        assertThat(owner.login(42)).hasStatus(200)
        val id = connectionId(42)
        assertThat(stranger.login(84)).hasStatus(200)
        assertFailsWith<ConnectionNotFoundException> {
            torrents.listPage(
                stranger.user!!.id,
                id,
                page = 1,
                limit = 100,
            )
        }
        assertFailsWith<ConnectionNotFoundException> {
            torrents.listPage(owner.user!!.id, UUID.randomUUID(), page = 1, limit = 100)
        }
        assertFailsWith<IllegalArgumentException> { torrents.listPage(owner.user!!.id, id, page = 0, limit = 100) }
        assertFailsWith<IllegalArgumentException> { torrents.listPage(owner.user!!.id, id, page = 1, limit = 0) }
        assertFailsWith<IllegalArgumentException> { torrents.listPage(owner.user!!.id, id, page = 1, limit = 5001) }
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
        assertThat(torrents.listPage(userId, id, page = 1, limit = 100).entries).hasSize(3)
        val ciphertext =
            jdbc.queryForObject<ByteArray>(
                "SELECT credentials FROM linked_account WHERE id = ?",
                id,
            )!!
        val refreshed = codec.decrypt<RealDebridCredentials>(ciphertext, contextFor(id))
        assertThat(refreshed.tokens.accessToken).isNotEqualTo(old.tokens.accessToken)
        assertThat(refreshed.tokens.refreshToken).isNotEqualTo(old.tokens.refreshToken)
        assertThat(refreshed.expiresAt.isAfter(Instant.now())).isTrue()
        assertThat(ciphertext.toString(Charsets.UTF_8).contains(refreshed.tokens.accessToken)).isFalse()
        assertThat(provider.refreshCalls.get()).isEqualTo(1)
        assertThat(torrents.listPage(userId, id, page = 1, limit = 100).entries).hasSize(3)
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
        assertThat(torrents.listPage(userId, id, page = 1, limit = 100).entries).hasSize(3)
        assertThat(provider.refreshCalls.get()).isEqualTo(1)
        assertThat(provider.torrentCalls.get()).isEqualTo(2)
        provider.rejectAllAccess = true
        assertFailsWith<ConnectionReauthorizationRequiredException> {
            torrents.listPage(userId, id, page = 1, limit = 100)
        }
        assertThat(provider.refreshCalls.get()).isEqualTo(2)
        assertThat(provider.torrentCalls.get()).isEqualTo(4)
    }

    @Test
    fun `temporary refresh failures release the lease and allow automatic recovery`() {
        val browser = Browser()
        assertThat(browser.login()).hasStatus(200)
        val userId = browser.user!!.id
        val id = connectionId()
        expireConnection(id)
        val original = connections.findOwned(userId, id)!!.credentials
        for (upstream in listOf(503, 429)) {
            provider.refreshStatus = upstream
            assertFailsWith<RestClientException> { torrents.listPage(userId, id, page = 1, limit = 100) }
            val row = connections.findOwned(userId, id)!!
            assertThat(row.credentials).isEqualTo(original)
            assertThat(row.refreshLeaseId).isNull()
        }
        provider.refreshStatus = 200
        assertThat(torrents.listPage(userId, id, page = 1, limit = 100).entries).hasSize(3)
    }

    @Test
    fun `rejected refresh blocks further calls and stale claims until the user reconnects`() {
        val browser = Browser()
        assertThat(browser.login()).hasStatus(200)
        val userId = browser.user!!.id
        val id = connectionId()
        for (upstream in listOf(400, 401, 403)) {
            expireConnection(id)
            val before = connections.findOwned(userId, id)!!
            val calls = provider.refreshCalls.get()
            provider.refreshStatus = upstream
            assertFailsWith<ConnectionReauthorizationRequiredException> {
                torrents.listPage(userId, id, page = 1, limit = 100)
            }
            val row = connections.findOwned(userId, id)!!
            assertThat(row.credentials).isEqualTo(before.credentials)
            assertThat(row.refreshLeaseId).isNull()
            assertThat(row.reauthorizationRequired).isTrue()
            assertThat(connections.claimRefresh(before)).isNull()

            provider.refreshStatus = 200
            assertFailsWith<ConnectionReauthorizationRequiredException> {
                torrents.listPage(userId, id, page = 1, limit = 100)
            }
            assertThat(provider.refreshCalls.get()).isEqualTo(calls + 1)
            assertThat(browser.connect()).hasStatus(200)
            assertThat(connections.findOwned(userId, id)!!.reauthorizationRequired).isFalse()
            assertThat(torrents.listPage(userId, id, page = 1, limit = 100).entries).hasSize(3)
        }
    }

    @Test
    fun `torrent provider failures and invalid rows do not trigger refresh`() {
        val browser = Browser()
        assertThat(browser.login()).hasStatus(200)
        val userId = browser.user!!.id
        val id = connectionId()
        for (status in listOf(451, 509)) {
            provider.torrentStatus = status
            val refusal = assertFailsWith<RealDebridException> { torrents.listPage(userId, id, page = 1, limit = 100) }
            assertThat(refusal.retryable).isFalse()
        }
        assertThat(provider.torrentCalls.get()).isEqualTo(2)
        provider.torrentStatus = 503
        assertFailsWith<RestClientException> { torrents.listPage(userId, id, page = 1, limit = 100) }
        provider.torrentStatus = 200
        provider.invalidTorrent = true
        assertFailsWith<RealDebridException> { torrents.listPage(userId, id, page = 1, limit = 100) }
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
                            executor.submit<LinkedAccount?> {
                                connections.claimRefresh(row)
                            }
                        }.mapNotNull { it.get() }
                assertThat(claims.size).isEqualTo(1)
                claims.single()
            }
        assertFailsWith<ConnectionBusyException> { torrents.listPage(userId, id, page = 1, limit = 100) }
        assertThat(provider.refreshCalls.get()).isEqualTo(0)
        jdbc.update(
            """
            UPDATE linked_account
            SET refresh_lease_until = CURRENT_TIMESTAMP - INTERVAL '1 second'
            WHERE id = ?
            """,
            id,
        )
        val newer = connections.claimRefresh(row)!!
        assertThat(newer.refreshLeaseId).isNotEqualTo(claim.refreshLeaseId)
        assertFailsWith<ConnectionBusyException> { connections.saveRefreshed(claim, row.credentials) }
        assertFailsWith<ConnectionBusyException> {
            connections.markReauthorizationRequired(
                claim,
                claim.refreshLeaseId,
            )
        }
        connections.releaseRefresh(claim)
        assertThat(connections.findOwned(userId, id)!!.refreshLeaseId).isEqualTo(newer.refreshLeaseId)
        // Rotate the grant through the same operation used by a successful reconnect.
        val replacement = codec.encrypt(connectionCredentials(id), contextFor(id))
        assertThat(
            connections.linkInventoryAccount(ServiceProvider.real_debrid, userId, "42", replacement),
        ).isEqualTo(id)
        assertFailsWith<ConnectionBusyException> { connections.saveRefreshed(newer, row.credentials) }
        assertThat(connections.findOwned(userId, id)!!.credentials).isEqualTo(replacement)
        connections.releaseRefresh(newer)
        assertFailsWith<ConnectionBusyException> { connections.markReauthorizationRequired(row) }
        assertThat(connections.findOwned(userId, id)!!.reauthorizationRequired).isFalse()
    }

    @Test
    fun `saved connection logs never include tokens private titles or upstream bodies`() {
        withCapturedLogs("vault.medialibrary") { events ->
            val browser = Browser()
            assertThat(browser.login()).hasStatus(200)
            val userId = browser.user!!.id
            val id = connectionId()
            val old = expireConnection(id)
            provider.refreshStatus = 503
            assertFailsWith<RestClientException> { torrents.listPage(userId, id, page = 1, limit = 100) }
            provider.refreshStatus = 200
            assertThat(torrents.listPage(userId, id, page = 1, limit = 100).entries).hasSize(3)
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
            torrents.listPage(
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
        val unknown = torrents.listPage(userId, id, page = 1, limit = 100)
        assertThat(unknown.totalCount).isNull()
        for (invalid in listOf("not-a-number", "-1")) {
            provider.totalCountHeader = invalid
            assertFailsWith<RealDebridException> { torrents.listPage(userId, id, page = 1, limit = 100) }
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
            codec.decrypt<RealDebridCredentials>(
                codec.encrypt(original, EncryptionContext("test")),
                EncryptionContext("test"),
            )
        assertThat(restored.client.clientId).isEqualTo("synthetic-client")
        assertThat(restored.tokens.accessToken).isEqualTo("synthetic-access")
        assertThat(restored.expiresAt).isEqualTo(Instant.parse(expiry))
        val encoded = codec.decrypt<JsonNode>(
            codec.encrypt(restored, EncryptionContext("test")),
            EncryptionContext("test"),
        )
        assertThat(encoded["client"]["client_id"].asString()).isEqualTo("synthetic-client")
        assertThat(encoded.has("@class")).isFalse()
    }
}
