package vault.medialibrary

import jakarta.servlet.http.Cookie
import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.testcontainers.postgresql.PostgreSQLContainer
import tools.jackson.databind.json.JsonMapper
import vault.medialibrary.connection.ConnectionRepository
import vault.medialibrary.credentials.ConnectionCredentials
import vault.medialibrary.credentials.CredentialCodec
import vault.medialibrary.login.DeviceLoginRepository
import vault.medialibrary.login.DeviceLoginSettings
import vault.medialibrary.login.LoginStateCodec
import java.util.UUID

@Import(TestcontainersConfiguration::class)
@SpringBootTest(
    properties = [
        "spring.docker.compose.enabled=false", "server.servlet.session.cookie.secure=false",
        "app.real-debrid.allowed-account-ids=42,84", "app.real-debrid.client-id=public-test-client",
        "app.real-debrid.login-lease=37s",
        "app.real-debrid.encryption-key=test-encryption-key",
    ],
)
@ActiveProfiles("test")
@AutoConfigureMockMvc
internal abstract class ApplicationIntegrationTest {
    @Autowired lateinit var mvc: MockMvc

    @Autowired lateinit var jdbc: JdbcTemplate

    @Autowired lateinit var attempts: DeviceLoginRepository

    @Autowired lateinit var codec: CredentialCodec

    @Autowired lateinit var loginStates: LoginStateCodec

    @Autowired lateinit var json: JsonMapper

    @Autowired lateinit var postgres: PostgreSQLContainer

    @Autowired lateinit var settings: DeviceLoginSettings

    @Autowired lateinit var connections: ConnectionRepository

    @BeforeEach
    fun resetDisposableDatabase() {
        jdbc.execute("TRUNCATE app_user, debrid_login, spring_session CASCADE")
        provider.devices.clear()
        provider.issuedTokens.clear()
        provider.refreshTokens.clear()
        provider.totalCountHeader = "3"
        provider.userFailure = false
        provider.invalidVerificationUrl = false
        provider.redirectDeviceStart = false
        provider.redirectCalls.set(0)
        provider.credentialsCalls.set(0)
        provider.tokenCalls.set(0)
        provider.refreshCalls.set(0)
        provider.torrentCalls.set(0)
        provider.refreshStatus = 200
        provider.torrentStatus = 200
        provider.rejectAllAccess = false
        provider.invalidTorrent = false
        provider.redirectTorrents = false
        provider.rejectedAccessTokens.clear()
    }

    protected fun localUserId(): UUID = jdbc.queryForObject("SELECT id FROM app_user LIMIT 1", UUID::class.java)!!
    protected fun connectionId(accountId: Long = 42): UUID =
        jdbc.queryForObject("SELECT id FROM debrid_connection WHERE account_id = ?", UUID::class.java, accountId)!!
    protected fun connectionCredentials(id: UUID): ConnectionCredentials = codec.decode(
        jdbc.queryForObject("SELECT credentials FROM debrid_connection WHERE id = ?", ByteArray::class.java, id)!!,
        ConnectionCredentials::class.java,
    )
    protected fun expireConnection(id: UUID): ConnectionCredentials {
        val old = connectionCredentials(id)
        jdbc.update(
            "UPDATE debrid_connection SET credentials = ? WHERE id = ?",
            codec.encode(ConnectionCredentials(old.client, old.tokens, java.time.Instant.now().minusSeconds(60))),
            id,
        )
        return old
    }

    protected fun ready() =
        jdbc.execute("UPDATE debrid_login SET next_poll_at = CURRENT_TIMESTAMP - INTERVAL '1 second'")

    protected inner class Browser {
        var cookie: Cookie? = null
        var token: String? = null
        fun csrf(): MvcResult = request(get("/api/auth/csrf"), csrf = false).also {
            token = json.readTree(it.response.contentAsString)["token"].asString()
        }
        fun start(): MvcResult {
            csrf()
            return request(post("/api/auth/real-debrid/start"))
        }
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
            return mvc.perform(builder).andReturn().also {
                it.response.getCookie("SESSION")?.let { value -> cookie = value }
            }
        }
    }

    protected val provider: TestRealDebrid get() = sharedProvider

    companion object {
        val sharedProvider = TestRealDebrid()

        @JvmStatic @DynamicPropertySource
        fun properties(registry: DynamicPropertyRegistry) {
            registry.add("app.real-debrid.oauth-url") { "${sharedProvider.base}/oauth/" }
            registry.add("spring.http.serviceclient.realdebrid.base-url") { "${sharedProvider.base}/rest/" }
        }
    }
}
