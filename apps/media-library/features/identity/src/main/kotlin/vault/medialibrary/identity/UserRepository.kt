package vault.medialibrary.identity

import org.jooq.DSLContext
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import vault.medialibrary.jooq.tables.references.APP_USER
import vault.medialibrary.jooq.tables.references.LOGIN_IDENTITY
import java.util.UUID

@Repository
class UserRepository(private val dsl: DSLContext) {
    @Transactional
    fun recordSignIn(identity: LoginIdentity, email: String, displayName: String?): AppUser {
        val existing = dsl
            .select(APP_USER.ID, APP_USER.EMAIL, APP_USER.DISPLAY_NAME, LOGIN_IDENTITY.EMAIL)
            .from(LOGIN_IDENTITY)
            .join(APP_USER)
            .on(APP_USER.ID.eq(LOGIN_IDENTITY.USER_ID))
            .where(LOGIN_IDENTITY.ISSUER.eq(identity.issuer))
            .and(LOGIN_IDENTITY.SUBJECT.eq(identity.subject))
            .fetchOne()

        val currentId = existing?.get(APP_USER.ID)
        if (existing != null && existing[LOGIN_IDENTITY.EMAIL] == email &&
            existing[APP_USER.EMAIL] == email && existing[APP_USER.DISPLAY_NAME] == displayName
        ) {
            return AppUser(requireNotNull(currentId), email, displayName)
        }

        val candidate = currentId ?: createUser(email, displayName)
        val owner = claimIdentity(identity, candidate, email)
        if (currentId == null) {
            if (owner == candidate) {
                return AppUser(owner, email, displayName)
            }
            // Another first sign-in won the unique (issuer, subject) constraint.
            dsl.deleteFrom(APP_USER).where(APP_USER.ID.eq(candidate)).execute()
        }

        dsl
            .update(APP_USER)
            .set(APP_USER.EMAIL, email)
            .set(APP_USER.DISPLAY_NAME, displayName)
            .where(APP_USER.ID.eq(owner))
            .execute()
        return AppUser(owner, email, displayName)
    }

    private fun createUser(email: String, displayName: String?): UUID = dsl
        .insertInto(APP_USER)
        .set(APP_USER.EMAIL, email)
        .set(APP_USER.DISPLAY_NAME, displayName)
        .returningResult(APP_USER.ID)
        .fetchSingle { requireNotNull(it.value1()) }

    private fun claimIdentity(identity: LoginIdentity, candidate: UUID, email: String): UUID = dsl
        .insertInto(LOGIN_IDENTITY)
        .set(LOGIN_IDENTITY.USER_ID, candidate)
        .set(LOGIN_IDENTITY.ISSUER, identity.issuer)
        .set(LOGIN_IDENTITY.SUBJECT, identity.subject)
        .set(LOGIN_IDENTITY.EMAIL, email)
        .onConflict(LOGIN_IDENTITY.ISSUER, LOGIN_IDENTITY.SUBJECT)
        .doUpdate()
        .set(LOGIN_IDENTITY.EMAIL, email)
        .returningResult(LOGIN_IDENTITY.USER_ID)
        .fetchSingle { requireNotNull(it.value1()) }

    fun find(id: UUID): AppUser? = dsl
        .select(APP_USER.ID, APP_USER.EMAIL, APP_USER.DISPLAY_NAME)
        .from(APP_USER)
        .where(APP_USER.ID.eq(id))
        .fetchOne { row ->
            AppUser(
                id = requireNotNull(row[APP_USER.ID]),
                email = requireNotNull(row[APP_USER.EMAIL]),
                displayName = row[APP_USER.DISPLAY_NAME],
            )
        }
}
