package vault.medialibrary

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import vault.medialibrary.realdebrid.DeviceLoginService
import jakarta.servlet.http.Cookie
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MvcResult
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.testcontainers.postgresql.PostgreSQLContainer
import tools.jackson.databind.json.JsonMapper
import vault.medialibrary.realdebrid.ConnectionCredentials
import vault.medialibrary.realdebrid.DeviceLoginRepository
import vault.medialibrary.realdebrid.LoginStateCodec
import vault.medialibrary.realdebrid.RealDebridSettings
import vault.medialibrary.realdebrid.AwaitingApproval
import vault.medialibrary.realdebrid.Approved
import vault.medialibrary.realdebrid.Authorized
import vault.medialibrary.realdebrid.DeviceCredentials
import vault.medialibrary.realdebrid.RealDebridUser
import vault.medialibrary.realdebrid.Tokens
import vault.medialibrary.realdebrid.LoginConflict
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.test.*

@Import(TestcontainersConfiguration::class)
@SpringBootTest(properties = [
    "spring.docker.compose.enabled=false", "server.servlet.session.cookie.secure=false",
    "app.real-debrid.allowed-account-ids=42,84", "app.real-debrid.client-id=public-test-client",
    "app.real-debrid.login-lease=37s",
    "app.real-debrid.encryption-key=test-encryption-key"
])
@ActiveProfiles("test")
@AutoConfigureMockMvc
class MediaLibraryApplicationTests {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var attempts: DeviceLoginRepository
    @Autowired lateinit var codec: LoginStateCodec
    @Autowired lateinit var json: JsonMapper
    @Autowired lateinit var postgres: PostgreSQLContainer
    @Autowired lateinit var settings: RealDebridSettings

    @BeforeEach
    fun resetDisposableDatabase() {
        jdbc.execute("TRUNCATE app_user, debrid_login, spring_session CASCADE")
        provider.userFailure = false
        provider.invalidVerificationUrl = false
        provider.redirectDeviceStart = false
        provider.redirectCalls.set(0)
        provider.credentialsCalls.set(0)
        provider.tokenCalls.set(0)
    }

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
                LoginStateCodec(RealDebridSettings(
                    clientId = settings.clientId, encryptionKey = key, oauthUrl = settings.oauthUrl,
                    restUrl = settings.restUrl, loginLease = settings.loginLease
                ), json)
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
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM debrid_login WHERE state IS NOT NULL", Int::class.java))
        assertEquals(403, browser.request(post("/logout").header("X-CSRF-TOKEN", requireNotNull(oldCsrf)), csrf = false).response.status)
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
            codec.decode(cipher, vault.medialibrary.realdebrid.LoginState::class.java)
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
        assertEquals(settings.loginLease.toMillis() - old.interval * 1000L, jdbc.queryForObject(
            "SELECT (EXTRACT(EPOCH FROM lease_until - next_poll_at) * 1000)::bigint FROM debrid_login WHERE id = ?",
            Long::class.java, id
        ))
        jdbc.execute("UPDATE debrid_login SET lease_until = CURRENT_TIMESTAMP - INTERVAL '1 second', next_poll_at = CURRENT_TIMESTAMP - INTERVAL '1 second'")
        val current = assertNotNull(attempts.claim(id))
        assertNotEquals(old.leaseId, current.leaseId)
        val state = codec.decode(old.state!!, vault.medialibrary.realdebrid.LoginState::class.java)
        assertFailsWith<LoginConflict> { attempts.checkpoint(old, state) }
        attempts.release(old)
        assertEquals(current.leaseId, attempts.find(id)!!.leaseId)
    }

    @Test
    fun `all persisted stages round trip with stable names and old attempts expire clearly`() {
        Browser().start()
        val id = jdbc.queryForObject("SELECT id FROM debrid_login", UUID::class.java)!!
        val waiting = codec.loginState(attempts.find(id)!!.state!!) as AwaitingApproval
        val credentials = DeviceCredentials("synthetic-client", "synthetic-secret")
        val tokens = Tokens("synthetic-access", "synthetic-refresh", 3600, "Bearer")
        val expiry = java.time.Instant.now().plusSeconds(3600)
        for ((state, stage) in listOf(
            waiting to "awaiting_approval",
            Approved(waiting.device, credentials) to "approved",
            Authorized(waiting.device, credentials, tokens, expiry) to "authorized"
        )) {
            val restored = codec.loginState(codec.encode(state))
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
        val waiting = codec.loginState(stale.state!!) as AwaitingApproval
        val state = Authorized(waiting.device, DeviceCredentials("replacement", "replacement-secret"),
            Tokens("replacement-access", "replacement-refresh", 3600, "Bearer"), java.time.Instant.now().plusSeconds(3600))
        jdbc.update("UPDATE debrid_login SET lease_until = CURRENT_TIMESTAMP - INTERVAL '1 second' WHERE id = ?", id)
        for (accountId in listOf(42L, 84L)) {
            assertFailsWith<LoginConflict> {
                attempts.complete(stale, RealDebridUser(accountId, "synthetic", "synthetic@example.invalid"), state)
            }
            assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM app_user", Int::class.java))
            assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM debrid_connection", Int::class.java))
            assertContentEquals(original, jdbc.queryForObject("SELECT credentials FROM debrid_connection", ByteArray::class.java))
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
            for (secret in listOf(code, "device-", "client-", "secret-", "access-", "refresh-",
                "PRIVATE_UPSTREAM_BODY", "user-42@example.test", "Bearer", browser.cookie!!.value)) {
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

    @Test
    fun `connection summaries are scoped to the signed-in user and never include credentials`() {
        val first = Browser()
        val second = Browser()
        assertEquals(200, first.login(42).response.status)
        assertEquals(200, second.login(84).response.status)

        for ((browser, accountId) in listOf(first to 42L, second to 84L)) {
            val connectionId = jdbc.queryForObject(
                "SELECT id FROM debrid_connection WHERE account_id = ?", UUID::class.java, accountId
            )!!
            val result = browser.request(get("/api/connections"))
            assertEquals(200, result.response.status)
            assertEquals(
                json.readTree("""[{"id":"$connectionId","accountId":$accountId,"provider":"real_debrid"}]"""),
                json.readTree(result.response.contentAsString)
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
    fun `pending approval and authenticated sessions survive restart and policy changes apply`() {
        val browser = Browser()
        val start = browser.start()
        val code = json.readTree(start.response.contentAsString)["userCode"].asString()
        provider.approve(code)
        ready()
        val client = HttpClient.newHttpClient()
        val arguments = arrayOf(
            "--server.port=0", "--spring.docker.compose.enabled=false",
            "--spring.datasource.url=${postgres.jdbcUrl}", "--spring.datasource.username=${postgres.username}",
            "--spring.datasource.password=${postgres.password}", "--server.servlet.session.cookie.secure=false",
            "--app.real-debrid.oauth-url=${provider.base}/oauth/", "--app.real-debrid.rest-url=${provider.base}/rest/",
            "--app.real-debrid.client-id=public-test-client",
            "--app.real-debrid.encryption-key=test-encryption-key", "--logging.level.root=WARN"
        )
        var cookie = browser.cookie!!.value
        var userId: String? = null
        for ((index, allowed) in listOf("42", "42", "84").withIndex()) {
            SpringApplicationBuilder(MediaLibraryApplication::class.java).profiles("test")
                .run(*arguments, "--app.real-debrid.allowed-account-ids=$allowed").use { application ->
                    val port = application.environment.getRequiredProperty("local.server.port")
                    val uri = "http://127.0.0.1:$port"
                    val builder = HttpRequest.newBuilder(URI(uri + if (index == 0) "/api/auth/real-debrid/complete" else "/api/me"))
                        .header("Cookie", "SESSION=$cookie")
                    if (index == 0) builder.header("X-CSRF-TOKEN", browser.token!!).POST(HttpRequest.BodyPublishers.noBody()) else builder.GET()
                    val result = client.send(builder.build(), HttpResponse.BodyHandlers.ofString())
                    assertEquals(if (index == 2) 403 else 200, result.statusCode(), result.body())
                    if (index == 0) {
                        userId = json.readTree(result.body())["id"].asString()
                        cookie = result.headers().allValues("set-cookie").single { it.startsWith("SESSION=") }
                            .substringAfter("SESSION=").substringBefore(';')
                    } else if (index == 1) assertContains(result.body(), userId!!)
                }
        }
    }

    private fun ready() = jdbc.execute("UPDATE debrid_login SET next_poll_at = CURRENT_TIMESTAMP - INTERVAL '1 second'")

    private inner class Browser {
        var cookie: Cookie? = null
        var token: String? = null
        fun csrf(): MvcResult = request(get("/api/auth/csrf"), csrf = false).also {
            token = json.readTree(it.response.contentAsString)["token"].asString()
        }
        fun start(): MvcResult { csrf(); return request(post("/api/auth/real-debrid/start")) }
        fun complete(): MvcResult = request(post("/api/auth/real-debrid/complete"))
        fun login(id: Long = 42): MvcResult {
            val result = start()
            provider.approve(json.readTree(result.response.contentAsString)["userCode"].asString(), id)
            ready()
            return complete()
        }
        fun request(builder: MockHttpServletRequestBuilder, csrf: Boolean = true): MvcResult {
            cookie?.let { builder.cookie(it) }
            if (csrf) token?.let { builder.header("X-CSRF-TOKEN", it) }
            return mvc.perform(builder).andReturn().also { it.response.getCookie("SESSION")?.let { value -> cookie = value } }
        }
    }

    companion object {
        private val provider = TestRealDebrid()
        @JvmStatic @DynamicPropertySource
        fun properties(registry: DynamicPropertyRegistry) {
            registry.add("app.real-debrid.oauth-url") { "${provider.base}/oauth/" }
            registry.add("app.real-debrid.rest-url") { "${provider.base}/rest/" }
        }
        @JvmStatic @AfterAll
        fun stopProvider() = provider.server.stop(0)
    }
}
