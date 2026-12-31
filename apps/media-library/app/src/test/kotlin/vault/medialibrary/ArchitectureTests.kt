package vault.medialibrary

import com.tngtech.archunit.base.DescribedPredicate
import com.tngtech.archunit.core.domain.AccessTarget
import com.tngtech.archunit.core.domain.JavaCall
import com.tngtech.archunit.core.domain.JavaClass
import com.tngtech.archunit.core.domain.properties.HasName
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices
import org.jooq.DSLContext
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.springframework.web.bind.annotation.RestController
import kotlin.test.assertEquals
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ArchitectureTests {
    private val classes =
        ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("vault.medialibrary")

    private val workflowImplementations =
        DescribedPredicate.describe<JavaClass>("workflow implementations") {
            it.simpleName in
                setOf("ConnectionSyncWorkflowImpl", "ConnectionScanWorkflowImpl", "IdentificationWorkflowImpl")
        }

    @Test
    fun `only repositories may depend on generated database records`() {
        noClasses()
            .that()
            .resideOutsideOfPackage("vault.medialibrary.jooq..")
            .and()
            .haveSimpleNameNotEndingWith("Repository")
            .and()
            .haveSimpleNameNotEndingWith("RepositoryKt")
            .and()
            .haveSimpleNameNotEndingWith("MediaLibraryKt")
            .should()
            .dependOnClassesThat()
            .resideInAPackage("vault.medialibrary.jooq.tables.records..")
            .check(classes)
    }

    @Test
    fun `top-level functions that touch generated records are only the repository snapshot mappers`() {
        val facade = classes["vault.medialibrary.MediaLibraryKt"]
        val touching =
            facade.methods
                .filter { method ->
                    val types =
                        method.rawParameterTypes + method.rawReturnType +
                            method.methodCallsFromSelf.map { it.targetOwner }
                    types.any { it.packageName.startsWith("vault.medialibrary.jooq.tables.records") }
                }.map { it.name }
                .toSortedSet()
        assertEquals(sortedSetOf("access\$snapshot", "snapshot"), touching)
    }

    @Test
    fun `controllers cannot query the database directly`() {
        noClasses()
            .that()
            .areAnnotatedWith(RestController::class.java)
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
    fun `workflow implementations do not access Spring HTTP or database infrastructure`() {
        noClasses()
            .that(workflowImplementations)
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                "org.springframework..",
                "org.jooq..",
                "java.net..",
                "java.sql..",
            ).check(classes)
        noClasses()
            .that(workflowImplementations)
            .should()
            .dependOnClassesThat()
            .haveSimpleNameEndingWith("Repository")
            .orShould()
            .dependOnClassesThat()
            .haveSimpleName("EncryptedJson")
            .check(classes)
    }
}
