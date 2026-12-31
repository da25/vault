package vault.medialibrary.persistence

import org.jooq.DSLContext
import org.jooq.impl.DSL.field
import java.time.Instant
import java.time.OffsetDateTime

/** Reads the current PostgreSQL wall clock (`clock_timestamp()`) for lease/deadline fencing. */
fun databaseTimestamp() = field("clock_timestamp()", OffsetDateTime::class.java)

fun DSLContext.databaseNow(): Instant = select(databaseTimestamp())
    .fetchSingle()
    .value1()
    .toInstant()
