plugins {
    alias(libs.plugins.jooq.codegen)
    alias(libs.plugins.flyway)
}

// Build tools use an explicit development/build database, separate from deployment settings.
val postgresPort = providers.environmentVariable("POSTGRES_PORT").getOrElse("64345")
val codegenUrl =
    providers
        .environmentVariable("CODEGEN_JDBC_URL")
        .getOrElse("jdbc:postgresql://127.0.0.1:$postgresPort/mydatabase")
val codegenUser = providers.environmentVariable("CODEGEN_JDBC_USER").getOrElse("myuser")
val codegenPassword = providers.environmentVariable("CODEGEN_JDBC_PASSWORD").getOrElse("secret")
val flywayMigration = configurations.create("flywayMigration")

dependencies {
    api(project(":platform:common"))
    api(libs.spring.boot.starter.jooq)
    implementation(libs.spring.boot.starter.flyway)
    implementation(libs.flyway.database.postgresql)
    jooqCodegen(libs.postgresql)
    add(flywayMigration.name, libs.postgresql)
    runtimeOnly(libs.postgresql)
}

flyway {
    url = codegenUrl
    user = codegenUser
    password = codegenPassword
    locations = arrayOf("filesystem:src/main/resources/db/migration")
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
                    "account_authorization|inventory_entry|" +
                    "entry_identification|identification_observation|identification_lease|" +
                    "service_provider|watch_status_sync|watch_status"
            }
            generate {
                isPojos = true
                isKotlinNotNullPojoAttributes = true
            }
            target {
                packageName = "vault.medialibrary.jooq"
                directory =
                    layout.buildDirectory
                        .dir("generated-sources/jooq")
                        .get()
                        .asFile.absolutePath
            }
        }
    }
}

tasks.named("jooqCodegen") {
    dependsOn(tasks.named("flywayMigrate"))
    inputs.dir("src/main/resources/db/migration").withPathSensitivity(PathSensitivity.RELATIVE)
}

kotlin.sourceSets.named("main") {
    kotlin.srcDir(layout.buildDirectory.dir("generated-sources/jooq"))
}

tasks.named("compileKotlin") {
    dependsOn(tasks.named("jooqCodegen"))
}
