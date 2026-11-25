// Flyway loads database support from the Gradle plugin classloader.
buildscript {
    repositories { mavenCentral() }
    dependencies { classpath("org.flywaydb:flyway-database-postgresql:12.4.0") }
}

plugins {
    kotlin("jvm") version "2.4.21"
    kotlin("plugin.spring") version "2.4.21"
    id("org.springframework.boot") version "4.1.2"
    id("io.spring.dependency-management") version "1.1.7"
    id("org.jooq.jooq-codegen-gradle") version "3.21.9"
    id("org.flywaydb.flyway") version "12.4.0"
    id("com.diffplug.spotless") version "8.12.0"
}

group = "vault"
version = "0.0.1-SNAPSHOT"
description = "media-library"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

repositories {
    mavenCentral()
}

// Build tools use an explicit development/build database, separate from deployment settings.
val postgresPort = providers.environmentVariable("POSTGRES_PORT").getOrElse("64345")
val codegenUrl = providers.environmentVariable("CODEGEN_JDBC_URL")
    .getOrElse("jdbc:postgresql://127.0.0.1:$postgresPort/mydatabase")
val codegenUser = providers.environmentVariable("CODEGEN_JDBC_USER").getOrElse("myuser")
val codegenPassword = providers.environmentVariable("CODEGEN_JDBC_PASSWORD").getOrElse("secret")
val flywayMigration = configurations.create("flywayMigration")
val temporalVersion = "1.40.0"

dependencies {
    jooqCodegen("org.postgresql:postgresql")
    add(flywayMigration.name, "org.postgresql:postgresql")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.springframework.boot:spring-boot-starter-jooq")
    implementation("org.springframework.boot:spring-boot-starter-restclient")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-session-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.flywaydb:flyway-database-postgresql")
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    implementation("io.github.oshai:kotlin-logging-jvm:8.0.7")
    implementation("io.temporal:temporal-spring-boot-starter:$temporalVersion") {
        // The starter includes its embedded test server; keep that out of the deployed application.
        exclude(group = "io.temporal", module = "temporal-testing")
    }
    implementation("org.springdoc:springdoc-openapi-starter-webmvc-ui:3.2.0")
    implementation("tools.jackson.module:jackson-module-kotlin")
    developmentOnly("org.springframework.boot:spring-boot-devtools")
    developmentOnly("org.springframework.boot:spring-boot-docker-compose")
    runtimeOnly("org.postgresql:postgresql")
    testImplementation("org.springframework.boot:spring-boot-starter-actuator-test")
    testImplementation("org.springframework.boot:spring-boot-starter-flyway-test")
    testImplementation("org.springframework.boot:spring-boot-starter-jooq-test")
    testImplementation("org.springframework.boot:spring-boot-starter-restclient-test")
    testImplementation("org.springframework.boot:spring-boot-starter-validation-test")
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.boot:spring-boot-starter-security-test")
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testImplementation("com.tngtech.archunit:archunit:1.5.1")
    testImplementation("io.temporal:temporal-testing:$temporalVersion")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

kotlin {
    compilerOptions {
        freeCompilerArgs.add("-Xjsr305=strict")
    }
}

tasks.withType<Test> {
    useJUnitPlatform()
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
                includes = "media|app_user|debrid_connection|debrid_login"
            }
            generate {
                isDaos = true
                isSpringAnnotations = true
                isSpringDao = true
                isKotlinNotNullPojoAttributes = true
            }
            target {
                packageName = "vault.medialibrary.jooq"
                directory = layout.buildDirectory.dir("generated-sources/jooq").get().asFile.absolutePath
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

spotless {
    val ktlintVersion = "1.8.0"
    kotlin {
        target("src/**/*.kt")
        ktlint(ktlintVersion).setEditorConfigPath("$projectDir/.editorconfig")
    }
    kotlinGradle {
        ktlint(ktlintVersion).setEditorConfigPath("$projectDir/.editorconfig")
    }
}
