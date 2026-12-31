package vault.medialibrary.connection.provider

import org.jooq.DSLContext
import org.springframework.beans.factory.SmartInitializingSingleton
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component
import vault.medialibrary.jooq.enums.ServiceProvider

/** Fails startup immediately if the PostgreSQL service_provider enum drifts from the Kotlin enum. */
@Component
@ConditionalOnProperty(name = ["app.schema-verification.enabled"], matchIfMissing = true)
class ServiceProviderSchemaVerifier(private val dsl: DSLContext) : SmartInitializingSingleton {
    override fun afterSingletonsInstantiated() {
        verify()
    }

    fun verify() {
        val dbValues =
            dsl
                .fetch(
                    """
                    SELECT e.enumlabel
                    FROM pg_enum e
                    JOIN pg_type t ON t.oid = e.enumtypid
                    JOIN pg_namespace n ON n.oid = t.typnamespace
                    WHERE t.typname = 'service_provider'
                      AND n.nspname = current_schema()
                    """.trimIndent(),
                ).getValues(0, String::class.java)
                .toSet()
        val kotlinValues = ServiceProvider.entries.map { it.literal }.toSet()
        check(dbValues == kotlinValues) {
            "Database service_provider enum $dbValues does not match Kotlin ServiceProvider $kotlinValues"
        }
    }
}
