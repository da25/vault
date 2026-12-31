import org.springframework.boot.gradle.tasks.run.BootRun

plugins {
    alias(libs.plugins.spring.boot)
    alias(libs.plugins.kover)

    alias(libs.plugins.jooq.codegen)
    alias(libs.plugins.flyway)
}

// Build tools use an explicit development/build database, separate from deployment settings.
val migrations = layout.projectDirectory.dir("src/main/resources/db/migration")
val generatedJooq = layout.buildDirectory.dir("generated-sources/jooq")
val codegenPort = providers.environmentVariable("CODEGEN_POSTGRES_PORT").getOrElse("64346")
val externalUrl = providers.environmentVariable("CODEGEN_JDBC_URL").orNull?.takeIf { it.isNotBlank() }
val codegenUrl = externalUrl ?: "jdbc:postgresql://127.0.0.1:$codegenPort/media_library_codegen"
val externalUser = providers.environmentVariable("CODEGEN_JDBC_USER").orNull
val externalPassword = providers.environmentVariable("CODEGEN_JDBC_PASSWORD").orNull
val codegenUser = externalUser ?: "codegen"
val codegenPassword = externalPassword ?: "codegen"
val flywayMigration = configurations.create("flywayMigration")

// Flyway accepts higher-priority overrides that jOOQ cannot see. Keep both on one build database.
require(
    !providers.environmentVariable("FLYWAY_URL").isPresent &&
        !providers.systemProperty("flyway.url").isPresent &&
        !providers.gradleProperty("flyway.url").isPresent,
) { "Use CODEGEN_JDBC_URL for the dedicated build database instead of overriding Flyway alone." }

if (externalUrl == null) {
    require(externalUser == null && externalPassword == null) {
        "Unset CODEGEN_JDBC_USER and CODEGEN_JDBC_PASSWORD for the managed codegen database."
    }
    val port = codegenPort.toIntOrNull()
    val runtimePort = providers.environmentVariable("POSTGRES_PORT").getOrElse("64345").toIntOrNull()
    require(port != null && port in 1..65535 && port != runtimePort) {
        "CODEGEN_POSTGRES_PORT must be a valid TCP port distinct from POSTGRES_PORT (default 64345)."
    }

    val startCodegenDatabase = tasks.register<Exec>("startCodegenDatabase") {
        description = "Start the disposable PostgreSQL database for Flyway and jOOQ."
        workingDir(rootProject.layout.projectDirectory)
        environment("CODEGEN_POSTGRES_PORT", codegenPort)
        commandLine("docker", "compose", "up", "--detach", "--wait", "--no-deps", "codegen")
    }
    tasks.named("flywayMigrate") {
        dependsOn(startCodegenDatabase)
    }
} else {
    val target = externalUrl.substringBefore('?')
    val database = target.substringAfterLast('/')
    require(target.matches(Regex("jdbc:postgresql://[^/]+/[a-zA-Z0-9_-]+")) && database != "mydatabase") {
        "Use a dedicated PostgreSQL build URL ending in a disposable database name, never mydatabase."
    }
    require(!externalUser.isNullOrBlank() && !externalPassword.isNullOrBlank()) {
        "Set CODEGEN_JDBC_USER and CODEGEN_JDBC_PASSWORD with CODEGEN_JDBC_URL, or unset all three."
    }
}

flyway {
    url = codegenUrl
    user = codegenUser
    password = codegenPassword
    locations = arrayOf("filesystem:${migrations.asFile.absolutePath}")
    // SQL migrations need drivers, not application classes (which depend on generation).
    configurations = arrayOf(flywayMigration.name)
    cleanDisabled = true
}

jooq {
    configuration {
        jdbc {
            driver = "org.postgresql.Driver"
            url = codegenUrl
            user = codegenUser
            password = codegenPassword
        }
        generator {
            name = "org.jooq.codegen.KotlinGenerator"
            database {
                name = "org.jooq.meta.postgres.PostgresDatabase"
                inputSchema = "public"
                includes =
                    "media|media_external_id|media_metadata_sync|" +
                    "app_user|login_identity|linked_account|inventory_sync|" +
                    "account_authorization|inventory_entry|inventory_scan_item|" +
                    "entry_identification|identification_observation|identification_lease|" +
                    "service_provider|watch_status_sync|watch_status"
            }
            target {
                packageName = "vault.medialibrary.jooq"
                directory = generatedJooq.get().asFile.absolutePath
            }
        }
    }
}

tasks.named("jooqCodegen") {
    dependsOn(tasks.named("flywayMigrate"))
    inputs.dir(migrations).withPathSensitivity(PathSensitivity.RELATIVE)
}

kotlin.sourceSets.named("main") {
    kotlin.srcDir(generatedJooq)
}

tasks.named("compileKotlin") {
    dependsOn(tasks.named("jooqCodegen"))
}

dependencies {
    jooqCodegen(platform(libs.spring.boot.dependencies))
    add(flywayMigration.name, platform(libs.spring.boot.dependencies))
    implementation(libs.jooq.core)
    jooqCodegen(libs.postgresql)
    add(flywayMigration.name, libs.postgresql)
    implementation(libs.kotlin.logging.jvm)
    implementation(libs.spring.web)
    implementation(libs.tink)
    implementation(libs.resilience4j.micrometer)
    implementation(libs.spring.boot.starter)
    implementation(libs.spring.boot.starter.webclient)
    implementation(libs.micrometer.core)
    implementation(libs.nimbus.oauth2)
    implementation(libs.jackson.databind)
    implementation(libs.spring.context)
    // AppPrincipal extends DefaultOidcUser. Login and filter configuration stay here.
    implementation(libs.spring.security.oauth2.core)
    implementation(libs.spring.boot.starter.oauth2.client)
    implementation(libs.spring.boot.starter.restclient)
    implementation(libs.resilience4j.ratelimiter)
    implementation(libs.spring.ai.starter.model.openai)
    implementation(libs.spring.ai.starter.model.google.genai)
    implementation(libs.json.schema.validator)
    implementation(libs.swagger.annotations.jakarta)
    implementation(libs.guava)
    constraints {
        implementation("com.google.errorprone:error_prone_annotations:2.48.0") {
            because("Align Guava annotations with the verified runtime version")
        }
    }
    implementation(libs.spring.tx)
    implementation(libs.temporal.sdk)
    // Temporal loads Kotlin method reference support at runtime for Async.function.
    runtimeOnly(libs.temporal.kotlin)
    implementation(libs.temporal.spring.boot.autoconfigure)
    implementation(libs.spring.boot.starter.validation)

    implementation(libs.temporal.spring.boot.starter) {
        // The starter includes its embedded test server; keep that out of the deployed application.
        exclude(group = "io.temporal", module = "temporal-testing")
    }
    implementation(libs.spring.boot.http.client)
    implementation(libs.spring.boot.starter.security)
    implementation(libs.spring.boot.starter.session.jdbc)
    implementation(libs.spring.boot.starter.actuator)
    implementation(libs.spring.boot.starter.webmvc)
    implementation(libs.spring.boot.starter.opentelemetry)
    implementation(libs.springdoc.openapi.starter.webmvc.ui)
    runtimeOnly(libs.spring.boot.starter.jooq)
    runtimeOnly(libs.spring.boot.starter.flyway)
    runtimeOnly(libs.flyway.database.postgresql)
    runtimeOnly(libs.postgresql)
    developmentOnly(libs.spring.boot.devtools)
    developmentOnly(libs.spring.boot.docker.compose)

    testImplementation(libs.spring.boot.starter.oauth2.client)
    testImplementation(libs.spring.ai.starter.model.openai)
    testImplementation(libs.spring.ai.starter.model.google.genai)
    testImplementation(libs.spring.boot.starter.actuator.test)
    testImplementation(libs.spring.boot.starter.flyway.test)
    testImplementation(libs.spring.boot.starter.jooq.test)
    testImplementation(libs.spring.boot.starter.restclient.test)
    testImplementation(libs.spring.boot.starter.validation.test)
    testImplementation(libs.spring.boot.starter.webmvc.test)
    testImplementation(libs.spring.boot.starter.security.test)
    testImplementation(libs.spring.boot.testcontainers)
    // Shaded WireMock avoids coupling its HTTP/JSON dependencies to the application stack.
    testImplementation(libs.wiremock.standalone)
    testImplementation(libs.mockk.jvm)
    testImplementation(libs.kotest.property.jvm)
    testImplementation(libs.archunit)
    testImplementation(libs.temporal.testing)
    testImplementation(libs.temporal.testing) {
        capabilities { requireCapability("io.temporal:temporal-testing-junit5") }
    }
    testImplementation(libs.testcontainers.junit.jupiter)
    testImplementation(libs.testcontainers.postgresql)
    testImplementation(libs.assertj.core)
    testImplementation(libs.junit.jupiter.params)
    testImplementation(libs.temporal.sdk)
    testImplementation(libs.spring.test)
}

tasks.named<BootRun>("bootRun") {
    workingDir = rootProject.projectDir
}

val openApiContract = rootProject.file("openapi.json")

tasks.named<Test>("test") {
    mustRunAfter("exportOpenApi")
    inputs.file(openApiContract).withPathSensitivity(PathSensitivity.NONE)
    systemProperty("openapi.contract.path", openApiContract.absolutePath)
}

tasks.register<Test>("exportOpenApi") {
    group = "documentation"
    description = "Exports the canonical OpenAPI 3 specification to openapi.json without starting a server."
    testClassesDirs = sourceSets.test
        .get()
        .output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform()
    filter {
        includeTestsMatching("vault.medialibrary.OpenApiContractTests")
    }
    systemProperty("openapi.contract.path", openApiContract.absolutePath)
    systemProperty("openapi.export", "true")
    outputs.upToDateWhen { false }
}

// Generated database bindings are not application behavior under test.
kover {
    // Coverage must never pull the contract writer into build, check or report tasks.
    currentProject {
        instrumentation {
            disabledForTestTasks.add("exportOpenApi")
        }
    }
    reports {
        total {
            verify { onCheck.set(false) }
        }
        filters {
            excludes { classes("vault.medialibrary.jooq.*") }
        }
    }
}
