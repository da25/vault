package vault.medialibrary.identity

import org.jooq.DSLContext
import org.springframework.stereotype.Repository
import vault.medialibrary.jooq.tables.references.APP_USER

@Repository
class UserRepository(private val dsl: DSLContext) {

    fun upsert(issuer: String, subject: String, email: String, displayName: String?): AppUser {
        val id = dsl.insertInto(APP_USER)
            .set(APP_USER.ISSUER, issuer)
            .set(APP_USER.SUBJECT, subject)
            .set(APP_USER.EMAIL, email)
            .set(APP_USER.DISPLAY_NAME, displayName)
            .onConflict(APP_USER.ISSUER, APP_USER.SUBJECT)
            .doUpdate()
            .set(APP_USER.EMAIL, email)
            .set(APP_USER.DISPLAY_NAME, displayName)
            .returningResult(APP_USER.ID)
            .fetchSingle(APP_USER.ID)
        return AppUser(requireNotNull(id), email, displayName)
    }

    fun find(id: java.util.UUID): AppUser? =
        dsl.select(APP_USER.ID, APP_USER.EMAIL, APP_USER.DISPLAY_NAME)
            .from(APP_USER)
            .where(APP_USER.ID.eq(id))
            .fetchOne { row ->
                AppUser(
                    id = requireNotNull(row[APP_USER.ID]),
                    email = requireNotNull(row[APP_USER.EMAIL]),
                    displayName = row[APP_USER.DISPLAY_NAME]
                )
            }
}
