package vault.medialibrary

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.queryForObject
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import vault.medialibrary.identity.LoginIdentity
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertFailsWith

@Timeout(30)
internal class UserIdentityTests : ApplicationIntegrationTest() {
    @Autowired
    lateinit var transactions: PlatformTransactionManager

    @Test
    fun `unchanged sign-in leaves both PostgreSQL row versions intact`() {
        val identity = LoginIdentity("https://issuer.invalid", "unchanged")
        fun versions() = jdbc.queryForMap(
            "SELECT u.xmin::text AS profile, i.xmin::text AS login FROM app_user u JOIN login_identity i ON u.id = i.user_id",
        )

        val original = users.recordSignIn(identity, "user@example.invalid", null)
        val before = versions()
        assertThat(users.recordSignIn(identity, original.email, null)).isEqualTo(original)
        assertThat(versions()).isEqualTo(before)
    }

    @Test
    fun `repeat sign-in preserves user and identity IDs while refreshing provider claims and current profile`() {
        val first = users.recordSignIn(
            LoginIdentity("https://issuer.invalid", "subject"),
            "first@example.invalid",
            "First",
        )
        val identity = jdbc.queryForObject<UUID>("SELECT id FROM login_identity")!!
        assertThat(identity.version()).isEqualTo(7)
        assertThat(first.id.version()).isEqualTo(7)
        val again = users.recordSignIn(
            LoginIdentity("https://issuer.invalid", "subject"),
            "changed@example.invalid",
            "Changed",
        )
        assertThat(again.id).isEqualTo(first.id)
        assertThat(jdbc.queryForObject<UUID>("SELECT id FROM login_identity")).isEqualTo(identity)
        assertThat(again.email).isEqualTo("changed@example.invalid")
        assertThat(again.displayName).isEqualTo("Changed")
        assertThat(users.find(first.id)).isEqualTo(again)
        assertThat(jdbc.queryForObject<String>("SELECT email FROM login_identity")).isEqualTo("changed@example.invalid")
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM app_user")).isEqualTo(1)
    }

    @Test
    fun `matching emails never merge distinct subjects or issuers`() {
        val first = users.recordSignIn(LoginIdentity("https://one.invalid", "one"), "same@example.invalid", "One")
        val otherSubject = users.recordSignIn(
            LoginIdentity("https://one.invalid", "two"),
            "same@example.invalid",
            "Two",
        )
        val otherIssuer = users.recordSignIn(
            LoginIdentity("https://two.invalid", "one"),
            "same@example.invalid",
            "Three",
        )
        assertThat(otherSubject.id).isNotEqualTo(first.id)
        assertThat(otherIssuer.id).isNotEqualTo(first.id)
        assertThat(otherIssuer.id).isNotEqualTo(otherSubject.id)
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM app_user")).isEqualTo(3)
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM login_identity")).isEqualTo(3)
    }

    @Test
    fun `concurrent first sign-ins converge without orphan users`() {
        val count = 8
        val barrier = CyclicBarrier(count)
        val results =
            Executors.newFixedThreadPool(count).use { executor ->
                executor
                    .invokeAll(
                        List(count) { index ->
                            Callable {
                                barrier.await(10, TimeUnit.SECONDS)
                                users.recordSignIn(
                                    LoginIdentity("https://issuer.invalid", "concurrent"),
                                    "user$index@example.invalid",
                                    "User $index",
                                )
                            }
                        },
                    ).map { it.get(10, TimeUnit.SECONDS) }
            }
        assertThat(
            results
                .map { it.id }
                .distinct()
                .size,
        ).isEqualTo(1)
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM app_user")).isEqualTo(1)
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM login_identity")).isEqualTo(1)
        assertThat(jdbc.queryForObject<UUID>("SELECT user_id FROM login_identity")).isEqualTo(results.first().id)
    }

    @Test
    fun `identity creation participates in the surrounding login transaction`() {
        assertFailsWith<IllegalStateException> {
            TransactionTemplate(transactions).execute {
                users.recordSignIn(
                    LoginIdentity("https://issuer.invalid", "rolled-back"),
                    "user@example.invalid",
                    "User",
                )
                error("Synthetic login finalization failure")
            }
        }
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM app_user")).isEqualTo(0)
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM login_identity")).isEqualTo(0)
    }

    @Test
    fun `a user can hold separate identity claims and deleting the user removes those claims`() {
        val user = users.recordSignIn(LoginIdentity("https://one.invalid", "one"), "profile@example.invalid", "Profile")
        // Future authenticated linking can insert another identity; there is no linking endpoint in this slice.
        jdbc.update(
            "INSERT INTO login_identity (user_id, issuer, subject, email) VALUES (?, ?, ?, ?)",
            user.id,
            "https://two.invalid",
            "two",
            "other-claim@example.invalid",
        )
        assertThat(
            jdbc.queryForObject<Int>("SELECT count(*) FROM login_identity WHERE user_id = ?", user.id),
        ).isEqualTo(2)
        assertThat(users.find(user.id)!!.email).isEqualTo("profile@example.invalid")
        jdbc.update("DELETE FROM app_user WHERE id = ?", user.id)
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM login_identity")).isEqualTo(0)
    }
}
