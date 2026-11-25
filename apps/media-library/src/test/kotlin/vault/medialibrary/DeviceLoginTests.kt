package vault.medialibrary

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import vault.medialibrary.credentials.ConnectionCredentials
import vault.medialibrary.credentials.CredentialCodec
import vault.medialibrary.credentials.CredentialSettings
import vault.medialibrary.login.Approved
import vault.medialibrary.login.Authorized
import vault.medialibrary.login.AwaitingApproval
import vault.medialibrary.login.DeviceLoginService
import vault.medialibrary.login.LoginConflict
import vault.medialibrary.provider.realdebrid.DeviceCredentials
import vault.medialibrary.provider.realdebrid.RealDebridUser
import vault.medialibrary.provider.realdebrid.Tokens
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

internal class DeviceLoginTests : ApplicationIntegrationTest() {
    @Test
    fun `only health and CSRF bootstrap are public`() {
        assertEquals(200, mvc.perform(get("/actuator/health")).andReturn().response.status)
        for (path in listOf("/api/me", "/api/connections", "/media", "/v3/api-docs")) {
            assertEquals(401, mvc.perform(get(path)).andReturn().response.status)
        }
        assertEquals(200, Browser().csrf().response.status)
        assertEquals(403, mvc.perform(post("/api/auth/real-debrid/start")).andReturn().response.status)
    }

    @Test
    fun `invalid encryption keys explain the required configuration without exposing the value`() {
        for (key in listOf("\${CONNECTION_ENCRYPTION_KEY}", "AA==")) {
            val error = assertFailsWith<IllegalArgumentException> {
                CredentialCodec(CredentialSettings(encryptionKey = key), json)
            }
            assertEquals("app.real-debrid.encryption-key must be a base64-encoded 32-byte key", error.message)
            assertFalse(error.message!!.contains(key))
        }
    }

    @Test
    fun `device approval creates one UUIDv7 identity and saves only encrypted credentials`() {
        val browser = Browser()
        val start = browser.start()
        val code = json.readTree(start.response.contentAsString)["userCode"].asString()
        assertFalse(start.response.contentAsString.contains("device-"))
        assertFalse(start.response.contentAsString.contains("deviceCode"))
        val initialCookie = browser.cookie!!.value
        val oldCsrf = browser.token
        provider.approve(code)
        ready()
        val complete = browser.complete()
        assertEquals(200, complete.response.status, complete.response.contentAsString)
        assertNotEquals(initialCookie, browser.cookie!!.value)
        val id = UUID.fromString(json.readTree(complete.response.contentAsString)["id"].asString())
        assertEquals(7, id.version())
        assertEquals(200, browser.request(get("/api/me")).response.status)
        val cipher = jdbc.queryForObject("SELECT credentials FROM debrid_connection", ByteArray::class.java)!!
        assertFalse(cipher.toString(Charsets.UTF_8).contains("access-"))
        val credentials = codec.decode(cipher, ConnectionCredentials::class.java)
        assertTrue(credentials.tokens.accessToken.startsWith("access-"))
        assertTrue(credentials.tokens.refreshToken.startsWith("refresh-"))
        assertNotNull(credentials.expiresAt)
        assertEquals(7, jdbc.queryForObject("SELECT id FROM debrid_connection", UUID::class.java)!!.version())
        assertEquals(
            0,
            jdbc.queryForObject(
                "SELECT count(*) FROM debrid_login WHERE state IS NOT NULL",
                Int::class.java,
            ),
        )
        assertEquals(
            403,
            browser.request(
                post("/logout").header(
                    "X-CSRF-TOKEN",
                    requireNotNull(oldCsrf),
                ),
                csrf = false,
            ).response.status,
        )
        browser.csrf()
        assertEquals(204, browser.request(post("/logout")).response.status)
        assertEquals(401, browser.request(get("/api/me")).response.status)
        val again = Browser().login()
        assertEquals(id.toString(), json.readTree(again.response.contentAsString)["id"].asString())
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM app_user", Int::class.java))
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM debrid_connection", Int::class.java))
    }

    @Test
    fun `starting twice reuses the same attempt and encrypted state rejects tampering`() {
        val browser = Browser()
        val first = browser.start()
        val second = browser.start()
        assertEquals(first.response.contentAsString, second.response.contentAsString)
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM debrid_login", Int::class.java))
        val cipher = jdbc.queryForObject("SELECT state FROM debrid_login", ByteArray::class.java)!!
        cipher[cipher.lastIndex] = (cipher.last().toInt() xor 1).toByte()
        assertFailsWith<IllegalStateException> {
            codec.decode(cipher, vault.medialibrary.login.LoginState::class.java)
        }
    }

    @Test
    fun `polling respects interval and approval stays pending without creating users`() {
        val browser = Browser()
        browser.start()
        assertEquals(202, browser.complete().response.status)
        assertEquals(0, provider.credentialsCalls.get())
        ready()
        assertEquals(202, browser.complete().response.status)
        assertEquals(1, provider.credentialsCalls.get())
        assertEquals(202, browser.complete().response.status)
        assertEquals(1, provider.credentialsCalls.get())
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM app_user", Int::class.java))
    }

    @Test
    fun `attempts cannot be completed by another browser and expired attempts fail closed`() {
        val owner = Browser()
        owner.start()
        val stranger = Browser()
        stranger.csrf()
        assertEquals(410, stranger.complete().response.status)
        jdbc.execute("UPDATE debrid_login SET expires_at = CURRENT_TIMESTAMP - INTERVAL '1 second'")
        assertEquals(410, owner.complete().response.status)
        assertEquals(0, provider.credentialsCalls.get())
    }

    @Test
    fun `non-allowlisted accounts never create application users or connections`() {
        val result = Browser().login(999)
        assertEquals(403, result.response.status)
        assertContains(result.response.contentAsString, "999")
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM app_user", Int::class.java))
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM debrid_connection", Int::class.java))
    }

    @Test
    fun `a failed user lookup resumes from encrypted tokens without redeeming twice`() {
        val browser = Browser()
        val start = browser.start()
        provider.approve(json.readTree(start.response.contentAsString)["userCode"].asString())
        provider.userFailure = true
        ready()
        val failure = browser.complete()
        assertEquals(502, failure.response.status)
        assertFalse(failure.response.contentAsString.contains("PRIVATE_UPSTREAM_BODY"))
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM app_user", Int::class.java))
        provider.userFailure = false
        ready()
        assertEquals(200, browser.complete().response.status)
        assertEquals(1, provider.tokenCalls.get())
        assertEquals(1, provider.credentialsCalls.get())
    }

    @Test
    fun `canceling a pending login is session-bound and idempotent`() {
        val owner = Browser()
        owner.start()
        val stranger = Browser()
        stranger.csrf()
        assertEquals(204, stranger.request(delete("/api/auth/real-debrid")).response.status)
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM debrid_login", Int::class.java))
        assertEquals(204, owner.request(delete("/api/auth/real-debrid")).response.status)
        assertEquals(204, owner.request(delete("/api/auth/real-debrid")).response.status)
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM debrid_login", Int::class.java))
        assertEquals(410, owner.complete().response.status)
    }

    @Test
    fun `invalid upstream verification links are rejected`() {
        provider.invalidVerificationUrl = true
        assertEquals(502, Browser().start().response.status)
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM debrid_login", Int::class.java))
    }

    @Test
    fun `configured HTTP client does not follow provider redirects`() {
        provider.redirectDeviceStart = true
        assertEquals(502, Browser().start().response.status)
        assertEquals(0, provider.redirectCalls.get())
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM debrid_login", Int::class.java))
    }

    @Test
    fun `database leases admit only one poll and fence stale requests`() {
        Browser().start()
        ready()
        val id = jdbc.queryForObject("SELECT id FROM debrid_login", UUID::class.java)!!
        Executors.newFixedThreadPool(4).use { executor ->
            val claims = (1..8).map { executor.submit<Any?> { attempts.claim(id) } }.mapNotNull { it.get() }
            assertEquals(1, claims.size)
        }
        val old = attempts.find(id)!!
        assertEquals(
            settings.loginLease.toMillis() - old.interval * 1000L,
            jdbc.queryForObject(
                """
            SELECT (EXTRACT(EPOCH FROM lease_until - next_poll_at) * 1000)::bigint
            FROM debrid_login WHERE id = ?
            """,
                Long::class.java,
                id,
            ),
        )
        jdbc.execute(
            """
            UPDATE debrid_login
            SET lease_until = CURRENT_TIMESTAMP - INTERVAL '1 second',
                next_poll_at = CURRENT_TIMESTAMP - INTERVAL '1 second'
        """,
        )
        val current = assertNotNull(attempts.claim(id))
        assertNotEquals(old.leaseId, current.leaseId)
        val state = codec.decode(old.state!!, vault.medialibrary.login.LoginState::class.java)
        assertFailsWith<LoginConflict> { attempts.checkpoint(old, state) }
        attempts.release(old)
        assertEquals(current.leaseId, attempts.find(id)!!.leaseId)
    }

    @Test
    fun `all persisted stages round trip with stable names and old attempts expire clearly`() {
        Browser().start()
        val id = jdbc.queryForObject("SELECT id FROM debrid_login", UUID::class.java)!!
        val waiting = loginStates.decode(attempts.find(id)!!.state!!) as AwaitingApproval
        val credentials = DeviceCredentials("synthetic-client", "synthetic-secret")
        val tokens = Tokens("synthetic-access", "synthetic-refresh", 3600, "Bearer")
        val expiry = java.time.Instant.now().plusSeconds(3600)
        for ((state, stage) in listOf(
            waiting to "awaiting_approval",
            Approved(waiting.device, credentials) to "approved",
            Authorized(waiting.device, credentials, tokens, expiry) to "authorized",
        )) {
            val restored = loginStates.decode(codec.encode(state))
            assertEquals(stage, json.readTree(json.writeValueAsBytes(restored))["stage"].asString())
            assertEquals(state.javaClass, restored.javaClass)
            assertEquals(waiting.device.deviceCode, restored.device.deviceCode)
            if (restored is Authorized) {
                assertEquals(tokens.accessToken, restored.tokens.accessToken)
                assertEquals(expiry, restored.tokensExpireAt)
            }
        }
        val browser = Browser()
        browser.start()
        val legacy = codec.encode(mapOf("device" to waiting.device))
        jdbc.update("UPDATE debrid_login SET state = ?", legacy)
        ready()
        assertEquals(410, browser.complete().response.status)
        assertEquals(0, provider.tokenCalls.get())
    }

    @Test
    fun `stale completion rolls back both new identity and existing connection updates`() {
        val existing = Browser()
        assertEquals(200, existing.login(42).response.status)
        val original = jdbc.queryForObject("SELECT credentials FROM debrid_connection", ByteArray::class.java)!!
        Browser().start()
        ready()
        val id = jdbc.queryForObject("SELECT id FROM debrid_login WHERE user_id IS NULL", UUID::class.java)!!
        val stale = attempts.claim(id)!!
        val waiting = loginStates.decode(stale.state!!) as AwaitingApproval
        val state = Authorized(
            waiting.device,
            DeviceCredentials("replacement", "replacement-secret"),
            Tokens(
                "replacement-access",
                "replacement-refresh",
                3600,
                "Bearer",
            ),
            java.time.Instant.now().plusSeconds(3600),
        )
        jdbc.update("UPDATE debrid_login SET lease_until = CURRENT_TIMESTAMP - INTERVAL '1 second' WHERE id = ?", id)
        for (accountId in listOf(42L, 84L)) {
            assertFailsWith<LoginConflict> {
                attempts.complete(stale, RealDebridUser(accountId, "synthetic", "synthetic@example.invalid"), state)
            }
            assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM app_user", Int::class.java))
            assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM debrid_connection", Int::class.java))
            assertContentEquals(
                original,
                jdbc.queryForObject(
                    "SELECT credentials FROM debrid_connection",
                    ByteArray::class.java,
                ),
            )
            assertNull(attempts.find(id)!!.userId)
        }
    }

    @Test
    fun `login events correlate checkpoints and failures without exposing secrets`() {
        val logger = LoggerFactory.getLogger(DeviceLoginService::class.java) as Logger
        val previousLevel = logger.level
        logger.level = Level.INFO
        val capture = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(capture)
        try {
            val browser = Browser()
            val start = browser.start()
            val code = json.readTree(start.response.contentAsString)["userCode"].asString()
            provider.approve(code)
            provider.userFailure = true
            ready()
            assertEquals(502, browser.complete().response.status)
            provider.userFailure = false
            ready()
            assertEquals(200, browser.complete().response.status)
            val events = capture.list
            assertTrue(events.any { it.message == "Device login attempt failed" })
            assertTrue(events.any { it.message == "Device login committed" })
            assertEquals(1, events.count { it.message == "Device token checkpoint saved" })
            assertTrue(events.all { event -> event.keyValuePairs.any { it.key == "attemptId" } })
            val output = events.joinToString { "${it.formattedMessage} ${it.keyValuePairs}" }
            for (secret in listOf(
                code, "device-", "client-", "secret-", "access-", "refresh-",
                "PRIVATE_UPSTREAM_BODY", "user-42@example.test", "Bearer", browser.cookie!!.value,
            )) {
                assertFalse(output.contains(secret), "Sensitive value leaked into login events")
            }
            assertTrue(events.all { it.throwableProxy == null })
        } finally {
            logger.detachAppender(capture)
            capture.stop()
            logger.level = previousLevel
        }
    }

    @Test
    fun `database rejects inconsistent attempt and lease pairs`() {
        Browser().start()
        assertFailsWith<DataIntegrityViolationException> {
            jdbc.execute("UPDATE debrid_login SET state = NULL")
        }
        assertFailsWith<DataIntegrityViolationException> {
            jdbc.execute("UPDATE debrid_login SET lease_id = uuidv7()")
        }
        assertFailsWith<DataIntegrityViolationException> {
            jdbc.execute("UPDATE debrid_login SET lease_until = CURRENT_TIMESTAMP")
        }
    }

    @Test
    fun `parallel browsers retain different identities`() {
        val first = Browser()
        val second = Browser()
        assertEquals(200, first.login(42).response.status)
        assertEquals(200, second.login(84).response.status)
        val firstId = json.readTree(first.request(get("/api/me")).response.contentAsString)["id"].asString()
        val secondId = json.readTree(second.request(get("/api/me")).response.contentAsString)["id"].asString()
        assertNotEquals(firstId, secondId)
    }
}
