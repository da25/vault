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

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ArchitectureTests {
    private val classes =
        ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("vault.medialibrary")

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
            .haveSimpleNameEndingWith("WorkflowImpl")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                "org.springframework..",
                "org.jooq..",
                "java.net..",
                "java.sql..",
                "vault.medialibrary.connection..",
                "vault.medialibrary.realdebrid..",
                "vault.medialibrary.simkl..",
                "vault.medialibrary.tmdb..",
            ).check(classes)
        noClasses()
            .that()
            .haveSimpleNameEndingWith("WorkflowImpl")
            .should()
            .dependOnClassesThat()
            .haveSimpleNameEndingWith("Repository")
            .orShould()
            .dependOnClassesThat()
            .haveSimpleName("CredentialCodec")
            .check(classes)
    }

    @Test
    fun `provider clients do not depend on application features or persistence`() {
        noClasses()
            .that()
            .resideInAPackage("vault.medialibrary.tmdb..")
            .or()
            .resideInAPackage("vault.medialibrary.simkl..")
            .or()
            .haveSimpleNameStartingWith("RealDebridClient")
            .or()
            .haveSimpleNameStartingWith("RealDebridApi")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                "vault.medialibrary.connection..",
                "vault.medialibrary.identity..",
                "vault.medialibrary.inventory..",
                "vault.medialibrary.identification..",
                "vault.medialibrary.media..",
                "vault.medialibrary.watchlist..",
                "vault.medialibrary.playback..",
                "vault.medialibrary.sync..",
                "vault.medialibrary.jooq..",
                "org.jooq..",
                "org.springframework.jdbc..",
            ).check(classes)
    }

    @Test
    fun `feature slices depend on capability ports rather than concrete provider packages or clients`() {
        noClasses()
            .that()
            .resideInAnyPackage(
                "vault.medialibrary.inventory..",
                "vault.medialibrary.identification..",
                "vault.medialibrary.media..",
                "vault.medialibrary.playback..",
                "vault.medialibrary.sync..",
                "vault.medialibrary.watchlist",
            ).should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                "vault.medialibrary.realdebrid..",
                "vault.medialibrary.simkl..",
                "vault.medialibrary.tmdb..",
            ).check(classes)
    }

    @Test
    fun `read-only feature slices do not mutate database tables directly`() {
        noClasses()
            .that()
            .resideInAnyPackage(
                "vault.medialibrary.media..",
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
