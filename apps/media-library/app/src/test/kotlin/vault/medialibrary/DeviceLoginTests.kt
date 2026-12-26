package vault.medialibrary

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.queryForObject
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import vault.medialibrary.connection.AccountAuthorizationRepository
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.realdebrid.ClaimedDeviceAuthorizationAttempt
import vault.medialibrary.realdebrid.DeviceAuthorizationAttempt
import vault.medialibrary.realdebrid.DeviceAuthorizationConflict
import vault.medialibrary.realdebrid.DeviceAuthorizationService
import vault.medialibrary.realdebrid.DeviceAuthorizationState
import vault.medialibrary.realdebrid.DeviceAuthorizationState.Approved
import vault.medialibrary.realdebrid.DeviceAuthorizationState.Authorized
import vault.medialibrary.realdebrid.DeviceAuthorizationState.AwaitingApproval
import vault.medialibrary.realdebrid.DeviceCredentials
import vault.medialibrary.realdebrid.RealDebridCredentials
import vault.medialibrary.realdebrid.RealDebridTokens
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

internal class DeviceLoginTests : ApplicationIntegrationTest() {
    @Autowired
    private lateinit var accountAuthorizations: AccountAuthorizationRepository

    @Test
    fun `only health and CSRF bootstrap are public`() {
        val health = mvc.perform(get("/actuator/health"))
        assertThat(health).hasStatus(200)
        assertThat(health.response.getHeader("X-Vault-Build")).isEqualTo("dev")
        for (path in listOf("/api/me", "/api/connections", "/media", "/v3/api-docs", "/actuator/info")) {
            val result = mvc.perform(get(path))
            assertThat(result).hasStatus(401)
            assertThat(result.response.getHeader("X-Vault-Build")).isEqualTo("dev")
        }
        assertThat(Browser().csrf()).hasStatus(200)
        assertThat(mvc.perform(post("/api/connection-authorizations"))).hasStatus(403)
    }

    @Test
    fun `authenticated actuator info exposes build commit SHA`() {
        val browser = Browser()
        browser.signIn("google-42")
        val info = browser.request(get("/actuator/info"))
        assertThat(info).hasStatus(200)
        assertThat(info.response.getHeader("X-Vault-Build")).isEqualTo("dev")
        assertThat(json.readTree(info.response.contentAsString)["build"]["sha"].asString()).isEqualTo("dev")
    }

    @Test
    fun `device authorization creates a UUIDv7 connection with encrypted credentials and logout invalidates session`() {
        val browser = Browser()
        val signedIn = browser.signIn("google-42")
        val start = browser.startAuthorization()
        assertThat(start).hasStatus(201)
        val startBody = json.readTree(start.response.contentAsString)
        val attemptId = startBody["id"].asString()
        val code = startBody["flow"]["userCode"].asString()
        assertThat(start.response.contentAsString.contains("device-")).isFalse()
        assertThat(start.response.contentAsString.contains("deviceCode")).isFalse()
        val fetched = browser.request(get("/api/connection-authorizations/$attemptId"))
        assertThat(fetched).hasStatus(200)
        assertThat(json.readTree(fetched.response.contentAsString)["status"].asString()).isEqualTo("PENDING")

        provider.approve(code, 42)
        ready()
        val complete = browser.completeAuthorization(attemptId)
        assertThat(complete).withFailMessage(complete.response.contentAsString).hasStatus(200)
        val completeBody = json.readTree(complete.response.contentAsString)
        assertThat(completeBody["status"].asString()).isEqualTo("COMPLETED")
        val connId = UUID.fromString(completeBody["connectionId"].asString())
        assertThat(connId.version()).isEqualTo(7)

        val me = browser.request(get("/api/me"))
        assertThat(me).hasStatus(200)
        assertThat(json.readTree(me.response.contentAsString)["id"].asString()).isEqualTo(signedIn.id.toString())

        val cipher = jdbc.queryForObject<ByteArray>("SELECT credentials FROM linked_account WHERE id = ?", connId)!!
        assertThat(cipher.toString(Charsets.UTF_8).contains("access-")).isFalse()
        val credentials = codec.decode(cipher, RealDebridCredentials::class.java)
        assertThat(credentials.tokens.accessToken.startsWith("access-")).isTrue()
        assertThat(credentials.tokens.refreshToken.startsWith("refresh-")).isTrue()
        assertNotNull(credentials.expiresAt)
        assertThat(
            jdbc.queryForObject<Int>(
                "SELECT count(*) FROM account_authorization WHERE state IS NOT NULL",
            ),
        ).isEqualTo(0)

        browser.csrf()
        assertThat(browser.request(post("/logout"))).hasStatus(204)
        assertThat(browser.request(get("/api/me"))).hasStatus(401)
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM app_user")).isEqualTo(1)
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM linked_account")).isEqualTo(1)
    }

    @Test
    fun `polling respects interval and approval stays pending without creating connections`() {
        val browser = Browser()
        browser.signIn("google-42")
        val attemptId = json.readTree(browser.startAuthorization().response.contentAsString)["id"].asString()
        assertThat(browser.completeAuthorization(attemptId)).hasStatus(202)
        assertThat(provider.credentialsCalls.get()).isEqualTo(0)
        ready()
        assertThat(browser.completeAuthorization(attemptId)).hasStatus(202)
        assertThat(provider.credentialsCalls.get()).isEqualTo(1)
        assertThat(browser.completeAuthorization(attemptId)).hasStatus(202)
        assertThat(provider.credentialsCalls.get()).isEqualTo(1)
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM linked_account")).isEqualTo(0)
    }

    @Test
    fun `attempts cannot be completed by another user and expired attempts fail closed`() {
        val owner = Browser()
        owner.signIn("google-owner")
        val attemptId = json.readTree(owner.startAuthorization().response.contentAsString)["id"].asString()
        val stranger = Browser()
        stranger.signIn("google-stranger")
        stranger.csrf()
        assertThat(stranger.completeAuthorization(attemptId)).hasStatus(410)
        jdbc.execute("UPDATE account_authorization SET expires_at = CURRENT_TIMESTAMP - INTERVAL '1 second'")
        assertThat(owner.completeAuthorization(attemptId)).hasStatus(410)
        assertThat(provider.credentialsCalls.get()).isEqualTo(0)
    }

    @Test
    fun `a failed user lookup resumes from encrypted tokens without redeeming twice`() {
        val browser = Browser()
        browser.signIn("google-42")
        val start = json.readTree(browser.startAuthorization().response.contentAsString)
        val attemptId = start["id"].asString()
        provider.approve(start["flow"]["userCode"].asString(), 42)
        provider.userFailure = true
        ready()
        val failure = browser.completeAuthorization(attemptId)
        assertThat(failure).hasStatus(502)
        assertThat(failure.response.contentAsString.contains("PRIVATE_UPSTREAM_BODY")).isFalse()
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM linked_account")).isEqualTo(0)
        provider.userFailure = false
        ready()
        assertThat(browser.completeAuthorization(attemptId)).hasStatus(200)
        assertThat(provider.tokenCalls.get()).isEqualTo(1)
        assertThat(provider.credentialsCalls.get()).isEqualTo(1)
    }

    @Test
    fun `canceling a pending authorization is user-bound and idempotent`() {
        val owner = Browser()
        owner.signIn("google-owner")
        val attemptId = json.readTree(owner.startAuthorization().response.contentAsString)["id"].asString()
        val stranger = Browser()
        stranger.signIn("google-stranger")
        stranger.csrf()
        assertThat(
            stranger.request(delete("/api/connection-authorizations/$attemptId")),
        ).hasStatus(204)
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM account_authorization")).isEqualTo(1)
        assertThat(
            owner.request(delete("/api/connection-authorizations/$attemptId")),
        ).hasStatus(204)
        assertThat(
            owner.request(delete("/api/connection-authorizations/$attemptId")),
        ).hasStatus(204)
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM account_authorization")).isEqualTo(0)
        assertThat(owner.completeAuthorization(attemptId)).hasStatus(410)
    }

    @Test
    fun `invalid upstream verification links are rejected`() {
        val browser = Browser()
        browser.signIn("google-42")
        provider.invalidVerificationUrl = true
        assertThat(browser.startAuthorization()).hasStatus(502)
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM account_authorization")).isEqualTo(0)
    }

    @Test
    fun `database leases admit only one poll and fence stale requests`() {
        val browser = Browser()
        val user = browser.signIn("google-42")
        browser.startAuthorization()
        ready()
        val id = jdbc.queryForObject<UUID>("SELECT id FROM account_authorization")!!
        val old =
            Executors.newFixedThreadPool(4).use { executor ->
                val claims =
                    (1..8)
                        .map {
                            executor.submit<ClaimedDeviceAuthorizationAttempt?> {
                                attempts.claim(id, user.id)
                            }
                        }.mapNotNull { it.get() }
                assertThat(claims.size).isEqualTo(1)
                claims.single()
            }
        assertThat(
            jdbc.queryForObject<Long>(
                """
            SELECT (EXTRACT(EPOCH FROM lease_until - next_poll_at) * 1000)::bigint
            FROM account_authorization WHERE id = ?
            """,
                id,
            ),
        ).isEqualTo(settings.authorizationLease.toMillis() - old.interval * 1000L)
        jdbc.execute(
            """
            UPDATE account_authorization
            SET lease_until = CURRENT_TIMESTAMP - INTERVAL '1 second',
                next_poll_at = CURRENT_TIMESTAMP - INTERVAL '1 second'
        """,
        )
        val current = assertNotNull(attempts.claim(id, user.id))
        assertThat(current.leaseId).isNotEqualTo(old.leaseId)
        val state = codec.decode(old.state, DeviceAuthorizationState::class.java)
        assertFailsWith<DeviceAuthorizationConflict> { attempts.checkpoint(old, state) }
        attempts.release(old)
        assertThat(
            jdbc.queryForObject<UUID>("SELECT lease_id FROM account_authorization WHERE id = ?", id),
        ).isEqualTo(current.leaseId)
    }

    @Test
    fun `all persisted stages round trip and unsupported stages require reapproval without leaking state`() {
        val browser = Browser()
        val user = browser.signIn("google-42")
        val attemptId = json.readTree(browser.startAuthorization().response.contentAsString)["id"].asString()
        val id = UUID.fromString(attemptId)
        val pending = attempts.find(id, user.id) as DeviceAuthorizationAttempt.Pending
        val waiting = loginStates.decode(pending.state) as AwaitingApproval
        val credentials = DeviceCredentials("synthetic-client", "synthetic-secret")
        val tokens = RealDebridTokens("synthetic-access", "synthetic-refresh", 3600, "Bearer")
        val expiry =
            Instant
                .now()
                .plusSeconds(3600)
        for ((state, stage) in listOf(
            waiting to "awaiting_approval",
            Approved(waiting.device, credentials) to "approved",
            Authorized(waiting.device, credentials, tokens, expiry) to "authorized",
        )) {
            val restored = loginStates.decode(codec.encode(state))
            assertThat(json.readTree(json.writeValueAsBytes(restored))["stage"].asString()).isEqualTo(stage)
            assertThat(restored::class).isEqualTo(state::class)
            assertThat(restored.device.deviceCode).isEqualTo(waiting.device.deviceCode)
            if (restored is Authorized) {
                assertThat(restored.tokens.accessToken).isEqualTo(tokens.accessToken)
                assertThat(restored.tokensExpireAt).isEqualTo(expiry)
            }
        }
        for (unsupported in listOf(
            mapOf("device" to waiting.device),
            mapOf("stage" to "PRIVATE_UNSUPPORTED_STAGE", "device" to waiting.device),
        )) {
            jdbc.update(
                "UPDATE account_authorization SET state = ? WHERE id = ?",
                codec.encode(unsupported),
                id,
            )
            ready()
            val failure = browser.completeAuthorization(attemptId)
            assertThat(failure).hasStatus(410)
            assertThat(failure.response.contentAsString).doesNotContain("PRIVATE_UNSUPPORTED_STAGE", "device-")
        }
        assertThat(provider.tokenCalls.get()).isEqualTo(0)
    }

    @Test
    fun `stale completion is fenced by lease expiration`() {
        val browser = Browser()
        val user = browser.signIn("google-42")
        assertThat(browser.connect(42)).hasStatus(200)
        val connId = connectionIdForUser(user.id, 42)
        val started = browser.startAuthorization()
        val id = UUID.fromString(json.readTree(started.response.contentAsString)["id"].asString())
        ready()
        val stale = attempts.claim(id, user.id)!!
        jdbc.update(
            "UPDATE account_authorization SET lease_until = CURRENT_TIMESTAMP - INTERVAL '1 second' WHERE id = ?",
            id,
        )
        assertFailsWith<DeviceAuthorizationConflict> {
            attempts.complete(stale, connId)
        }
        assertThat(attempts.find(id, user.id)).isInstanceOf(DeviceAuthorizationAttempt.Pending::class.java)
    }

    @Test
    fun `authorization events correlate checkpoints and failures without exposing secrets`() {
        withCapturedLogs(DeviceAuthorizationService::class.java.name) { events ->
            val browser = Browser()
            browser.signIn("google-42")
            val start = json.readTree(browser.startAuthorization().response.contentAsString)
            val attemptId = start["id"].asString()
            val code = start["flow"]["userCode"].asString()
            provider.approve(code, 42)
            provider.userFailure = true
            ready()
            assertThat(browser.completeAuthorization(attemptId)).hasStatus(502)
            provider.userFailure = false
            ready()
            assertThat(browser.completeAuthorization(attemptId)).hasStatus(200)
            assertThat(events.map { it.message }).contains(
                "Device authorization attempt failed",
                "Device authorization committed",
            )
            assertThat(events.count { it.message == "Device token checkpoint saved" }).isEqualTo(1)
            assertThat(events).allSatisfy { event ->
                assertThat(event.keyValuePairs.map { it.key }).contains("attemptId")
            }
            val output = events.joinToString { "${it.formattedMessage} ${it.keyValuePairs}" }
            for (secret in listOf(
                code,
                "device-",
                "client-",
                "secret-",
                "access-",
                "refresh-",
                "PRIVATE_UPSTREAM_BODY",
                "user-42@example.test",
                "Bearer",
                browser.cookie!!.value,
            )) {
                assertThat(
                    output.contains(secret),
                ).withFailMessage("Sensitive value leaked into authorization events").isFalse()
            }
            assertThat(events).allSatisfy { assertThat(it.throwableProxy).isNull() }
        }
    }

    @Test
    fun `parallel browsers retain different identities`() {
        val first = Browser()
        val second = Browser()
        first.signIn("google-42")
        second.signIn("google-84")
        val firstId =
            json
                .readTree(
                    first
                        .request(get("/api/me"))
                        .response.contentAsString,
                )["id"]
                .asString()
        val secondId =
            json
                .readTree(
                    second
                        .request(get("/api/me"))
                        .response.contentAsString,
                )["id"]
                .asString()
        assertThat(secondId).isNotEqualTo(firstId)
    }

    @Test
    fun `account authorizations are isolated by provider for the same user`() {
        val browser = Browser()
        val user = browser.signIn("google-42")
        val started = browser.startAuthorization()
        val id = UUID.fromString(json.readTree(started.response.contentAsString)["id"].asString())
        ready()

        assertThat(accountAuthorizations.find(ServiceProvider.simkl, user.id, id)).isNull()
        assertThat(accountAuthorizations.claim(ServiceProvider.simkl, user.id, id, Duration.ofSeconds(30))).isNull()
        assertThat(accountAuthorizations.cancel(ServiceProvider.simkl, user.id, id)).isFalse()

        // The underlying Real-Debrid authorization remains intact and claimable.
        assertThat(accountAuthorizations.find(ServiceProvider.real_debrid, user.id, id)).isNotNull()
        assertThat(accountAuthorizations.claim(ServiceProvider.real_debrid, user.id, id, Duration.ofSeconds(30)))
            .isNotNull()
    }
}
