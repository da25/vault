package vault.medialibrary.persistence

import org.jooq.DSLContext
import org.jooq.impl.DSL.field
import java.time.Instant
import java.time.OffsetDateTime

/** Reads the authoritative PostgreSQL statement clock (`clock_timestamp()`) for lease/deadline fencing. */
fun DSLContext.databaseNow(): Instant = select(field("clock_timestamp()", OffsetDateTime::class.java))
    .fetchSingle()
    .value1()
    .toInstant()
