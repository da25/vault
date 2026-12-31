plugins {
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

dependencies {
    api(libs.jooq.core)
    jooqCodegen(platform(libs.spring.boot.dependencies))
    jooqCodegen(libs.postgresql)
    add(flywayMigration.name, platform(libs.spring.boot.dependencies))
    add(flywayMigration.name, libs.postgresql)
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
