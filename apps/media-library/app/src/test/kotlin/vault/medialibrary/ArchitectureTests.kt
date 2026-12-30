package vault.medialibrary

import com.tngtech.archunit.core.domain.AccessTarget
import com.tngtech.archunit.core.domain.JavaCall
import com.tngtech.archunit.core.domain.properties.HasName
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices
import org.jooq.DSLContext
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.springframework.web.bind.annotation.RestController
import vault.medialibrary.crypto.EncryptedJson

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ArchitectureTests {
    private val classes =
        ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("vault.medialibrary")

    @Test
    fun `only repositories may depend on generated database records`() {
        noClasses()
            .that()
            .resideOutsideOfPackage("vault.medialibrary.jooq..")
            .and()
            .haveSimpleNameNotEndingWith("Repository")
            .and()
            .haveSimpleNameNotEndingWith("RepositoryKt")
            .should()
            .dependOnClassesThat()
            .resideInAPackage("vault.medialibrary.jooq.tables.records..")
            .check(classes)
    }

    @Test
    fun `only identification depends on model SDKs and Spring AI`() {
        noClasses()
            .that()
            .resideOutsideOfPackage("vault.medialibrary.identification..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage("org.springframework.ai..", "com.openai..", "com.google.genai..")
            .check(classes)
    }

    @Test
    fun `controllers and synchronization cannot query the database directly`() {
        noClasses()
            .that()
            .areAnnotatedWith(RestController::class.java)
            .or()
            .resideInAPackage("vault.medialibrary.sync..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                "org.jooq..",
                "java.sql..",
                "javax.sql..",
                "org.springframework.jdbc..",
                "vault.medialibrary.jooq.tables..",
                "vault.medialibrary.persistence..",
            ).check(classes)
    }

    @Test
    fun `feature packages remain acyclic`() {
        slices()
            .matching("vault.medialibrary.(*)..")
            .should()
            .beFreeOfCycles()
            .check(classes)
    }

    @Test
    fun `workflow implementations do not access Spring HTTP or database infrastructure`() {
        noClasses()
            .that()
            .resideInAPackage("vault.medialibrary.sync.workflows..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                "org.springframework..",
                "org.jooq..",
                "java.net..",
                "java.sql..",
                "vault.medialibrary.crypto..",
                "vault.medialibrary.inventory.persistence..",
                "vault.medialibrary.identification.persistence..",
                "vault.medialibrary.connection..",
                "vault.medialibrary.realdebrid..",
                "vault.medialibrary.simkl..",
                "vault.medialibrary.tmdb..",
            ).check(classes)
        noClasses()
            .that()
            .resideInAPackage("vault.medialibrary.sync.workflows..")
            .should()
            .dependOnClassesThat()
            .haveSimpleNameEndingWith("Repository")
            .orShould()
            .dependOnClassesThat()
            .haveSimpleName("EncryptedJson")
            .check(classes)
    }

    @Test
    fun `provider clients do not depend on application features or persistence`() {
        noClasses()
            .that()
            .resideInAnyPackage("vault.medialibrary.tmdb..")
            .or()
            .resideInAPackage("vault.medialibrary.simkl..")
            .or()
            .resideInAPackage("vault.medialibrary.realdebrid.client..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                "vault.medialibrary.connection..",
                "vault.medialibrary.identity..",
                "vault.medialibrary.inventory..",
                "vault.medialibrary.identification..",
                "vault.medialibrary.library..",
                "vault.medialibrary.watchlist..",
                "vault.medialibrary.playback..",
                "vault.medialibrary.sync..",
                "vault.medialibrary.jooq..",
                "vault.medialibrary.persistence..",
                "vault.medialibrary.catalog..",
                "org.jooq..",
                "java.sql..",
                "javax.sql..",
                "org.springframework.jdbc..",
            ).check(classes)
    }

    @Test
    fun `feature slices depend on capability ports rather than concrete provider packages or clients`() {
        noClasses()
            .that()
            .resideInAnyPackage(
                "vault.medialibrary.inventory..",
                "vault.medialibrary.library..",
                "vault.medialibrary.playback..",
                "vault.medialibrary.sync..",
                "vault.medialibrary.watchlist",
                "vault.medialibrary.watchlist.query..",
            ).should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                "vault.medialibrary.realdebrid..",
                "vault.medialibrary.simkl..",
                "vault.medialibrary.tmdb..",
            ).check(classes)
    }

    @Test
    fun `Simkl and TMDB providers are independent`() {
        for ((client, other) in listOf("tmdb" to "simkl", "simkl" to "tmdb")) {
            noClasses()
                .that()
                .resideInAPackage("vault.medialibrary.$client..")
                .should()
                .dependOnClassesThat()
                .resideInAPackage("vault.medialibrary.$other..")
                .check(classes)
        }
    }

    @Test
    fun `only the identification tools and entry identifier use movie and artwork providers in identification`() {
        noClasses()
            .that()
            .resideInAPackage("vault.medialibrary.identification..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage("vault.medialibrary.realdebrid..", "vault.medialibrary.simkl..")
            .check(classes)
        noClasses()
            .that()
            .resideInAPackage("vault.medialibrary.identification..")
            .and()
            .haveSimpleNameNotStartingWith("IdentificationTools")
            .and()
            .haveSimpleNameNotStartingWith("EntryIdentifier")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage("vault.medialibrary.tmdb..")
            .check(classes)
    }

    @Test
    fun `read-only feature slices do not mutate database tables directly`() {
        noClasses()
            .that()
            .resideInAnyPackage(
                "vault.medialibrary.library..",
                "vault.medialibrary.playback..",
            ).should()
            .callMethodWhere(
                JavaCall.Predicates
                    .target(AccessTarget.Predicates.declaredIn(DSLContext::class.java))
                    .and(
                        JavaCall.Predicates.target(
                            HasName.Predicates.nameMatching("insertInto|update|deleteFrom|delete|execute"),
                        ),
                    ),
            ).check(classes)
    }
}
