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
    fun upsert(issuer: String, subject: String, email: String, displayName: String?): AppUser {
        val existing =
            dsl
                .select(LOGIN_IDENTITY.USER_ID)
                .from(LOGIN_IDENTITY)
                .where(
                    LOGIN_IDENTITY.ISSUER
                        .eq(issuer)
                        .and(LOGIN_IDENTITY.SUBJECT.eq(subject)),
                ).fetchOne(LOGIN_IDENTITY.USER_ID)
        val candidate =
            existing ?: dsl
                .insertInto(APP_USER)
                .set(APP_USER.EMAIL, email)
                .set(APP_USER.DISPLAY_NAME, displayName)
                .returningResult(APP_USER.ID)
                .fetchSingle(APP_USER.ID)!!
        val id =
            dsl
                .insertInto(LOGIN_IDENTITY)
                .set(LOGIN_IDENTITY.USER_ID, candidate)
                .set(LOGIN_IDENTITY.ISSUER, issuer)
                .set(LOGIN_IDENTITY.SUBJECT, subject)
                .set(LOGIN_IDENTITY.EMAIL, email)
                .onConflict(LOGIN_IDENTITY.ISSUER, LOGIN_IDENTITY.SUBJECT)
                .doUpdate()
                .set(LOGIN_IDENTITY.EMAIL, email)
                .returningResult(LOGIN_IDENTITY.USER_ID)
                .fetchSingle(LOGIN_IDENTITY.USER_ID)!!
        // The unique identity chooses the winner of concurrent first sign-ins. Remove only our unused candidate.
        if (existing == null && id != candidate) {
            dsl
                .deleteFrom(APP_USER)
                .where(APP_USER.ID.eq(candidate))
                .execute()
        }
        // Refresh the profile from the identity provider without merging accounts by email.
        return dsl
            .update(APP_USER)
            .set(APP_USER.EMAIL, email)
            .set(APP_USER.DISPLAY_NAME, displayName)
            .where(APP_USER.ID.eq(id))
            .returningResult(APP_USER.ID, APP_USER.EMAIL, APP_USER.DISPLAY_NAME)
            .fetchSingle { row ->
                AppUser(
                    id = requireNotNull(row[APP_USER.ID]),
                    email = requireNotNull(row[APP_USER.EMAIL]),
                    displayName = row[APP_USER.DISPLAY_NAME],
                )
            }
    }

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
