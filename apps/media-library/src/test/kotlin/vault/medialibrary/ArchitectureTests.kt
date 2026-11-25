package vault.medialibrary

import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ArchitectureTests {
    private val classes = ClassFileImporter()
        .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
        .importPackages("vault.medialibrary")

    @Test
    fun `feature packages remain acyclic`() {
        slices().matching("vault.medialibrary.(*)..").should().beFreeOfCycles().check(classes)
    }

    @Test
    fun `provider adapters do not depend on application features or persistence`() {
        noClasses().that().resideInAPackage("vault.medialibrary.provider..")
            .should().dependOnClassesThat().resideInAnyPackage(
                "vault.medialibrary.connection..", "vault.medialibrary.login..",
                "vault.medialibrary.credentials..", "vault.medialibrary.identity..",
                "vault.medialibrary.security..", "vault.medialibrary.web..",
                "vault.medialibrary.jooq..", "org.jooq..", "org.springframework.jdbc..",
            ).check(classes)
    }
}
