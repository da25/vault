package vault.medialibrary

import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance

/**
 * Generated from the former Gradle module graph (api and implementation edges, with api transitivity).
 * Keeps each former module inside the packages its build file allowed, now that one module holds them all.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ModuleBoundaryTests {
    private val classes =
        ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("vault.medialibrary")

    @Test
    fun `platform infrastructure stays inside its Gradle-declared dependencies`() {
        // visible: none
        noClasses()
            .that()
            .resideInAnyPackage(
                "vault.medialibrary.concurrency..",
                "vault.medialibrary.crypto..",
                "vault.medialibrary.failure..",
                "vault.medialibrary.http..",
                "vault.medialibrary.web..",
            ).should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                "vault.medialibrary.jooq..",
                "vault.medialibrary.persistence..",
                "vault.medialibrary.realdebrid..",
                "vault.medialibrary.simkl..",
                "vault.medialibrary.tmdb..",
                "vault.medialibrary.catalog..",
                "vault.medialibrary.identity..",
                "vault.medialibrary.connection..",
                "vault.medialibrary.inventory..",
                "vault.medialibrary.identification..",
                "vault.medialibrary.library..",
                "vault.medialibrary.watchlist..",
                "vault.medialibrary.playback..",
                "vault.medialibrary.sync..",
                "vault.medialibrary.api..",
                "vault.medialibrary.integrations..",
                "vault.medialibrary.operations..",
            ).check(classes)
    }

    @Test
    fun `platform persistence stays inside its Gradle-declared dependencies`() {
        // visible: none
        noClasses()
            .that()
            .resideInAnyPackage(
                "vault.medialibrary.jooq..",
                "vault.medialibrary.persistence..",
            ).should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                "vault.medialibrary.concurrency..",
                "vault.medialibrary.crypto..",
                "vault.medialibrary.failure..",
                "vault.medialibrary.http..",
                "vault.medialibrary.web..",
                "vault.medialibrary.realdebrid..",
                "vault.medialibrary.simkl..",
                "vault.medialibrary.tmdb..",
                "vault.medialibrary.catalog..",
                "vault.medialibrary.identity..",
                "vault.medialibrary.connection..",
                "vault.medialibrary.inventory..",
                "vault.medialibrary.identification..",
                "vault.medialibrary.library..",
                "vault.medialibrary.watchlist..",
                "vault.medialibrary.playback..",
                "vault.medialibrary.sync..",
                "vault.medialibrary.api..",
                "vault.medialibrary.integrations..",
                "vault.medialibrary.operations..",
            ).check(classes)
    }

    @Test
    fun `connectors real-debrid stays inside its Gradle-declared dependencies`() {
        // visible: features/connections, platform/infrastructure, platform/persistence
        noClasses()
            .that()
            .resideInAnyPackage(
                "vault.medialibrary.realdebrid..",
            ).should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                "vault.medialibrary.simkl..",
                "vault.medialibrary.tmdb..",
                "vault.medialibrary.catalog..",
                "vault.medialibrary.identity..",
                "vault.medialibrary.inventory..",
                "vault.medialibrary.identification..",
                "vault.medialibrary.library..",
                "vault.medialibrary.watchlist..",
                "vault.medialibrary.playback..",
                "vault.medialibrary.sync..",
                "vault.medialibrary.api..",
                "vault.medialibrary.integrations..",
                "vault.medialibrary.operations..",
            ).check(classes)
    }

    @Test
    fun `connectors simkl stays inside its Gradle-declared dependencies`() {
        // visible: platform/infrastructure
        noClasses()
            .that()
            .resideInAnyPackage(
                "vault.medialibrary.simkl..",
            ).should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                "vault.medialibrary.jooq..",
                "vault.medialibrary.persistence..",
                "vault.medialibrary.realdebrid..",
                "vault.medialibrary.tmdb..",
                "vault.medialibrary.catalog..",
                "vault.medialibrary.identity..",
                "vault.medialibrary.connection..",
                "vault.medialibrary.inventory..",
                "vault.medialibrary.identification..",
                "vault.medialibrary.library..",
                "vault.medialibrary.watchlist..",
                "vault.medialibrary.playback..",
                "vault.medialibrary.sync..",
                "vault.medialibrary.api..",
                "vault.medialibrary.integrations..",
                "vault.medialibrary.operations..",
            ).check(classes)
    }

    @Test
    fun `connectors tmdb stays inside its Gradle-declared dependencies`() {
        // visible: platform/infrastructure
        noClasses()
            .that()
            .resideInAnyPackage(
                "vault.medialibrary.tmdb..",
            ).should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                "vault.medialibrary.jooq..",
                "vault.medialibrary.persistence..",
                "vault.medialibrary.realdebrid..",
                "vault.medialibrary.simkl..",
                "vault.medialibrary.catalog..",
                "vault.medialibrary.identity..",
                "vault.medialibrary.connection..",
                "vault.medialibrary.inventory..",
                "vault.medialibrary.identification..",
                "vault.medialibrary.library..",
                "vault.medialibrary.watchlist..",
                "vault.medialibrary.playback..",
                "vault.medialibrary.sync..",
                "vault.medialibrary.api..",
                "vault.medialibrary.integrations..",
                "vault.medialibrary.operations..",
            ).check(classes)
    }

    @Test
    fun `features catalog stays inside its Gradle-declared dependencies`() {
        // visible: platform/persistence
        noClasses()
            .that()
            .resideInAnyPackage(
                "vault.medialibrary.catalog..",
            ).should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                "vault.medialibrary.concurrency..",
                "vault.medialibrary.crypto..",
                "vault.medialibrary.failure..",
                "vault.medialibrary.http..",
                "vault.medialibrary.web..",
                "vault.medialibrary.realdebrid..",
                "vault.medialibrary.simkl..",
                "vault.medialibrary.tmdb..",
                "vault.medialibrary.identity..",
                "vault.medialibrary.connection..",
                "vault.medialibrary.inventory..",
                "vault.medialibrary.identification..",
                "vault.medialibrary.library..",
                "vault.medialibrary.watchlist..",
                "vault.medialibrary.playback..",
                "vault.medialibrary.sync..",
                "vault.medialibrary.api..",
                "vault.medialibrary.integrations..",
                "vault.medialibrary.operations..",
            ).check(classes)
    }

    @Test
    fun `features identity stays inside its Gradle-declared dependencies`() {
        // visible: platform/persistence
        noClasses()
            .that()
            .resideInAnyPackage(
                "vault.medialibrary.identity..",
            ).should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                "vault.medialibrary.concurrency..",
                "vault.medialibrary.crypto..",
                "vault.medialibrary.failure..",
                "vault.medialibrary.http..",
                "vault.medialibrary.web..",
                "vault.medialibrary.realdebrid..",
                "vault.medialibrary.simkl..",
                "vault.medialibrary.tmdb..",
                "vault.medialibrary.catalog..",
                "vault.medialibrary.connection..",
                "vault.medialibrary.inventory..",
                "vault.medialibrary.identification..",
                "vault.medialibrary.library..",
                "vault.medialibrary.watchlist..",
                "vault.medialibrary.playback..",
                "vault.medialibrary.sync..",
                "vault.medialibrary.api..",
                "vault.medialibrary.integrations..",
                "vault.medialibrary.operations..",
            ).check(classes)
    }

    @Test
    fun `features connections stays inside its Gradle-declared dependencies`() {
        // visible: features/identity, platform/infrastructure, platform/persistence
        noClasses()
            .that()
            .resideInAnyPackage(
                "vault.medialibrary.connection..",
            ).should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                "vault.medialibrary.realdebrid..",
                "vault.medialibrary.simkl..",
                "vault.medialibrary.tmdb..",
                "vault.medialibrary.catalog..",
                "vault.medialibrary.inventory..",
                "vault.medialibrary.identification..",
                "vault.medialibrary.library..",
                "vault.medialibrary.watchlist..",
                "vault.medialibrary.playback..",
                "vault.medialibrary.sync..",
                "vault.medialibrary.api..",
                "vault.medialibrary.integrations..",
                "vault.medialibrary.operations..",
            ).check(classes)
    }

    @Test
    fun `features inventory stays inside its Gradle-declared dependencies`() {
        // visible: features/connections, platform/persistence
        noClasses()
            .that()
            .resideInAnyPackage(
                "vault.medialibrary.inventory..",
            ).should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                "vault.medialibrary.concurrency..",
                "vault.medialibrary.crypto..",
                "vault.medialibrary.failure..",
                "vault.medialibrary.http..",
                "vault.medialibrary.web..",
                "vault.medialibrary.realdebrid..",
                "vault.medialibrary.simkl..",
                "vault.medialibrary.tmdb..",
                "vault.medialibrary.catalog..",
                "vault.medialibrary.identity..",
                "vault.medialibrary.identification..",
                "vault.medialibrary.library..",
                "vault.medialibrary.watchlist..",
                "vault.medialibrary.playback..",
                "vault.medialibrary.sync..",
                "vault.medialibrary.api..",
                "vault.medialibrary.integrations..",
                "vault.medialibrary.operations..",
            ).check(classes)
    }

    @Test
    fun `features identification stays inside its Gradle-declared dependencies`() {
        // visible: connectors/tmdb, features/catalog, features/connections, features/inventory, platform/infrastructure, platform/persistence
        noClasses()
            .that()
            .resideInAnyPackage(
                "vault.medialibrary.identification..",
            ).should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                "vault.medialibrary.realdebrid..",
                "vault.medialibrary.simkl..",
                "vault.medialibrary.identity..",
                "vault.medialibrary.library..",
                "vault.medialibrary.watchlist..",
                "vault.medialibrary.playback..",
                "vault.medialibrary.sync..",
                "vault.medialibrary.api..",
                "vault.medialibrary.integrations..",
                "vault.medialibrary.operations..",
            ).check(classes)
    }

    @Test
    fun `features library stays inside its Gradle-declared dependencies`() {
        // visible: features/connections, features/identity, features/inventory, platform/infrastructure, platform/persistence
        noClasses()
            .that()
            .resideInAnyPackage(
                "vault.medialibrary.library..",
            ).should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                "vault.medialibrary.realdebrid..",
                "vault.medialibrary.simkl..",
                "vault.medialibrary.tmdb..",
                "vault.medialibrary.catalog..",
                "vault.medialibrary.identification..",
                "vault.medialibrary.watchlist..",
                "vault.medialibrary.playback..",
                "vault.medialibrary.sync..",
                "vault.medialibrary.api..",
                "vault.medialibrary.integrations..",
                "vault.medialibrary.operations..",
            ).check(classes)
    }

    @Test
    fun `features watchlist stays inside its Gradle-declared dependencies`() {
        // visible: connectors/simkl, features/catalog, features/connections, features/identity, features/library, platform/infrastructure, platform/persistence
        noClasses()
            .that()
            .resideInAnyPackage(
                "vault.medialibrary.watchlist..",
            ).should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                "vault.medialibrary.realdebrid..",
                "vault.medialibrary.tmdb..",
                "vault.medialibrary.inventory..",
                "vault.medialibrary.identification..",
                "vault.medialibrary.playback..",
                "vault.medialibrary.sync..",
                "vault.medialibrary.api..",
                "vault.medialibrary.integrations..",
                "vault.medialibrary.operations..",
            ).check(classes)
    }

    @Test
    fun `features playback stays inside its Gradle-declared dependencies`() {
        // visible: features/connections, features/identity, features/inventory, platform/infrastructure, platform/persistence
        noClasses()
            .that()
            .resideInAnyPackage(
                "vault.medialibrary.playback..",
            ).should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                "vault.medialibrary.realdebrid..",
                "vault.medialibrary.simkl..",
                "vault.medialibrary.tmdb..",
                "vault.medialibrary.catalog..",
                "vault.medialibrary.identification..",
                "vault.medialibrary.library..",
                "vault.medialibrary.watchlist..",
                "vault.medialibrary.sync..",
                "vault.medialibrary.api..",
                "vault.medialibrary.integrations..",
                "vault.medialibrary.operations..",
            ).check(classes)
    }

    @Test
    fun `features sync stays inside its Gradle-declared dependencies`() {
        // visible: features/connections, features/identification, features/identity, features/inventory, platform/infrastructure, platform/persistence
        noClasses()
            .that()
            .resideInAnyPackage(
                "vault.medialibrary.sync..",
            ).should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                "vault.medialibrary.realdebrid..",
                "vault.medialibrary.simkl..",
                "vault.medialibrary.tmdb..",
                "vault.medialibrary.catalog..",
                "vault.medialibrary.library..",
                "vault.medialibrary.watchlist..",
                "vault.medialibrary.playback..",
                "vault.medialibrary.api..",
                "vault.medialibrary.integrations..",
                "vault.medialibrary.operations..",
            ).check(classes)
    }
}
