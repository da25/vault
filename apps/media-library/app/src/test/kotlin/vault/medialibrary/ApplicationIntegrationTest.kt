package vault.medialibrary

import jakarta.servlet.http.Cookie
import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.queryForObject
import org.springframework.security.core.authority.AuthorityUtils
import org.springframework.security.core.context.SecurityContextImpl
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken
import org.springframework.security.oauth2.core.oidc.OidcIdToken
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser
import org.springframework.security.web.context.HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY
import org.springframework.session.Session
import org.springframework.session.SessionRepository
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.jdbc.Sql
import org.springframework.test.context.jdbc.SqlMergeMode
import org.springframework.test.web.servlet.assertj.MockMvcTester
import org.springframework.test.web.servlet.assertj.MvcTestResult
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.testcontainers.postgresql.PostgreSQLContainer
import tools.jackson.databind.json.JsonMapper
import vault.medialibrary.connection.LinkedAccountRepository
import vault.medialibrary.crypto.EncryptedJson
import vault.medialibrary.crypto.EncryptionContext
import vault.medialibrary.identity.AppPrincipal
import vault.medialibrary.identity.AppUser
import vault.medialibrary.identity.LoginIdentity
import vault.medialibrary.identity.UserRepository
import vault.medialibrary.inventory.InventorySource
import vault.medialibrary.realdebrid.RealDebridCredentials
import vault.medialibrary.realdebrid.authorization.DeviceAuthorizationProperties
import vault.medialibrary.realdebrid.authorization.DeviceAuthorizationRepository
import vault.medialibrary.realdebrid.authorization.DeviceAuthorizationStateCodec
import vault.medialibrary.realdebrid.credentialContext
import java.time.Instant
import java.util.Base64
import java.util.UUID

internal const val TEST_TINK_KEYSET =
    """{"primaryKeyId":1,"key":[{"keyData":{"typeUrl":"type.googleapis.com/google.crypto.tink.AesGcmKey","value":"GiAAAQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHw==","keyMaterialType":"SYMMETRIC"},"status":"ENABLED","keyId":1,"outputPrefixType":"TINK"}]}"""

@Import(TestcontainersConfiguration::class, TestIdentificationModel::class)
@SpringBootTest(
    properties = [
        "spring.docker.compose.enabled=false", "server.servlet.session.cookie.secure=false",
        "spring.security.oauth2.client.registration.google.client-id=synthetic-google-client",
        "spring.security.oauth2.client.registration.google.client-secret=synthetic-google-secret",
        "app.real-debrid.client-id=public-test-client",
        "app.real-debrid.authorization-lease=37s", "app.real-debrid.request-interval=1ms",
        "app.crypto.keyset-json=$TEST_TINK_KEYSET",
    ],
)
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SqlMergeMode(SqlMergeMode.MergeMode.MERGE)
@Sql(scripts = ["/sql/cleanup.sql"], executionPhase = Sql.ExecutionPhase.BEFORE_TEST_METHOD)
@Sql(scripts = ["/sql/cleanup.sql"], executionPhase = Sql.ExecutionPhase.AFTER_TEST_METHOD)
internal abstract class ApplicationIntegrationTest {
    @Autowired lateinit var mvc: MockMvcTester

    @Autowired lateinit var jdbc: JdbcTemplate

    @Autowired lateinit var attempts: DeviceAuthorizationRepository

    @Autowired lateinit var codec: EncryptedJson

    @Autowired lateinit var loginStates: DeviceAuthorizationStateCodec

    @Autowired lateinit var json: JsonMapper

    @Autowired lateinit var postgres: PostgreSQLContainer

    @Autowired lateinit var settings: DeviceAuthorizationProperties

    @Autowired lateinit var connections: LinkedAccountRepository

    @Autowired lateinit var torrents: InventorySource

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var sessions: SessionRepository<out Session>

    @BeforeEach
    fun resetSyntheticProvider() {
        provider.reset()
    }

    protected fun localUserId(): UUID = jdbc.queryForObject<UUID>("SELECT id FROM app_user LIMIT 1")!!

    protected fun connectionId(accountId: Long = 42): UUID = jdbc.queryForObject<UUID>(
        "SELECT id FROM linked_account WHERE external_account_id = ? LIMIT 1",
        accountId.toString(),
    )!!

    protected fun connectionIdForUser(userId: UUID, accountId: Long = 42): UUID = jdbc.queryForObject<UUID>(
        "SELECT id FROM linked_account WHERE user_id = ? AND external_account_id = ?",
        userId,
        accountId.toString(),
    )!!

    protected fun contextFor(id: UUID): EncryptionContext = jdbc.queryForObject(
        "SELECT user_id, external_account_id FROM linked_account WHERE id = ?",
        { row, _ -> credentialContext(row.getObject(1, UUID::class.java), row.getString(2)) },
        id,
    )

    protected fun connectionCredentials(id: UUID): RealDebridCredentials = codec.decrypt<RealDebridCredentials>(
        jdbc.queryForObject<ByteArray>("SELECT credentials FROM linked_account WHERE id = ?", id)!!,
        contextFor(id),
    )

    protected fun expireConnection(id: UUID): RealDebridCredentials {
        val old = connectionCredentials(id)
        jdbc.update(
            "UPDATE linked_account SET credentials = ? WHERE id = ?",
            codec.encrypt(
                RealDebridCredentials(
                    old.client,
                    old.tokens,
                    Instant
                        .now()
                        .minusSeconds(60),
                ),
                contextFor(id),
            ),
            id,
        )
        return old
    }

    protected fun ready() {
        jdbc.execute(
            "UPDATE account_authorization SET next_poll_at = CURRENT_TIMESTAMP - INTERVAL '1 second'",
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun saveSession(authentication: OAuth2AuthenticationToken): Cookie {
        val repository = sessions as SessionRepository<Session>
        val session = repository.createSession()
        session.setAttribute(SPRING_SECURITY_CONTEXT_KEY, SecurityContextImpl(authentication))
        repository.save(session)
        val encoded = Base64.getEncoder().encodeToString(session.id.toByteArray(Charsets.UTF_8))
        return Cookie("SESSION", encoded)
    }

    protected inner class Browser {
        var cookie: Cookie? = null
        var token: String? = null
        var user: AppUser? = null

        fun csrf(): MvcTestResult = request(get("/api/auth/csrf"), csrf = false).also {
            token = json.readTree(it.response.contentAsString)["token"].asString()
        }

        fun signIn(
            subject: String = "user-42",
            email: String = "$subject@example.test",
            displayName: String = subject,
        ): AppUser {
            val signedIn = users.recordSignIn(LoginIdentity("https://accounts.google.com", subject), email, displayName)
            val now = Instant.now()
            val idToken =
                OidcIdToken(
                    "synthetic-id-token",
                    now,
                    now.plusSeconds(3600),
                    mapOf(
                        "iss" to "https://accounts.google.com",
                        "sub" to subject,
                        "email" to email,
                        "email_verified" to true,
                        "name" to displayName,
                    ),
                )
            val oidcUser = DefaultOidcUser(AuthorityUtils.createAuthorityList("OIDC_USER"), idToken)
            val principal = AppPrincipal(signedIn.id, oidcUser)
            val auth = OAuth2AuthenticationToken(principal, principal.authorities, "google")
            cookie = saveSession(auth)
            token = null
            user = signedIn
            return signedIn
        }

        fun startAuthorization(): MvcTestResult {
            csrf()
            return request(
                post("/api/connection-authorizations")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"provider":"real_debrid"}"""),
            )
        }

        fun completeAuthorization(attemptId: String): MvcTestResult =
            request(post("/api/connection-authorizations/$attemptId/complete"))

        fun connect(id: Long = 42): MvcTestResult {
            val started = startAuthorization()
            check(started.response.status == 201) { started.response.contentAsString }
            val body = json.readTree(started.response.contentAsString)
            provider.approve(body["flow"]["userCode"].asString(), id)
            ready()
            return completeAuthorization(body["id"].asString())
        }

        fun login(id: Long = 42): MvcTestResult {
            signIn("user-$id")
            return connect(id)
        }

        fun request(builder: MockHttpServletRequestBuilder, csrf: Boolean = true): MvcTestResult {
            cookie?.let { builder.cookie(it) }
            if (csrf) {
                token?.let { builder.header("X-CSRF-TOKEN", it) }
            }
            return mvc.perform(builder).also {
                it.response
                    .getCookie("SESSION")
                    ?.let { value -> cookie = value }
            }
        }
    }

    protected val provider: TestRealDebrid get() = sharedProvider

    companion object {
        val sharedProvider = TestRealDebrid()

        @JvmStatic
        @DynamicPropertySource
        fun properties(registry: DynamicPropertyRegistry) {
            registry.add("app.real-debrid.oauth-url") { "${sharedProvider.base}/oauth/" }
            registry.add("spring.http.serviceclient.realdebrid.base-url") { "${sharedProvider.base}/rest/" }
        }
    }
}
