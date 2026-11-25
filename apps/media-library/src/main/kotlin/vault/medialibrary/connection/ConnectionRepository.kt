package vault.medialibrary.connection

import org.jooq.DSLContext
import org.springframework.stereotype.Repository
import vault.medialibrary.jooq.tables.references.DEBRID_CONNECTION
import java.util.UUID

data class ConnectionSummary(val id: UUID, val accountId: Long) {
    val provider: String = "real_debrid"
}

@Repository
class ConnectionRepository(private val dsl: DSLContext) {
    fun findByUserId(userId: UUID): List<ConnectionSummary> =
        dsl.select(DEBRID_CONNECTION.ID, DEBRID_CONNECTION.ACCOUNT_ID)
            .from(DEBRID_CONNECTION)
            .where(DEBRID_CONNECTION.USER_ID.eq(userId))
            .orderBy(DEBRID_CONNECTION.ID)
            .fetch { row ->
                ConnectionSummary(
                    id = requireNotNull(row[DEBRID_CONNECTION.ID]),
                    accountId = requireNotNull(row[DEBRID_CONNECTION.ACCOUNT_ID])
                )
            }
}
