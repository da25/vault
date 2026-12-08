import dev.detekt.gradle.Detekt
import io.spring.gradle.dependencymanagement.dsl.DependencyManagementExtension
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

// Flyway loads database support from the Gradle plugin classloader.
buildscript {
    val flywayVersion =
        Regex("""^flyway\s*=\s*"([^"]+)"""", RegexOption.MULTILINE)
            .find(file("gradle/libs.versions.toml").readText())!!
            .groupValues[1]
    repositories { mavenCentral() }
    dependencies { classpath("org.flywaydb:flyway-database-postgresql:$flywayVersion") }
}

plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.spring) apply false
    alias(libs.plugins.spring.boot) apply false
    alias(libs.plugins.spring.dependency.management) apply false
    alias(libs.plugins.jooq.codegen) apply false
    alias(libs.plugins.flyway) apply false
    alias(libs.plugins.spotless)
    alias(libs.plugins.kover) apply false
    alias(libs.plugins.detekt)
}

allprojects {
    group = "vault"
    version = "0.0.1-SNAPSHOT"
    repositories { mavenCentral() }
    dependencyLocking { lockAllConfigurations() }
}

val catalog = libs
val kotlinVersion = libs.versions.kotlin.asProvider().get()

subprojects {
    if (childProjects.isNotEmpty()) {
        return@subprojects
    }
    apply(plugin = "org.jetbrains.kotlin.jvm")
    apply(plugin = "org.jetbrains.kotlin.plugin.spring")
    apply(plugin = "io.spring.dependency-management")
    if (name != "app") {
        apply(plugin = "java-library")
    }

    extensions.configure<JavaPluginExtension> {
        toolchain {
            languageVersion = JavaLanguageVersion.of(
                catalog.versions.java
                    .get()
                    .toInt(),
            )
        }
    }

    extra["kotlin.version"] = kotlinVersion

    extensions.configure<DependencyManagementExtension> {
        imports {
            mavenBom(
                catalog.spring.boot.dependencies
                    .get()
                    .toString(),
            )
            mavenBom(
                catalog.spring.ai.bom
                    .get()
                    .toString(),
            )
        }
    }

    extensions.configure<KotlinJvmProjectExtension> {
        compilerOptions {
            javaParameters = true // Spring AI method tools use Java reflection parameter names.
            freeCompilerArgs.add("-Xjsr305=strict")
        }
    }

    dependencies {
        add("implementation", catalog.kotlin.reflect)
        add("implementation", catalog.jackson.module.kotlin)
        add("testImplementation", catalog.kotlin.test.junit5)
        add("testRuntimeOnly", catalog.junit.platform.launcher)
    }

    tasks.withType<Test> {
        useJUnitPlatform()
    }
}

spotless {
    val ktlintVersion = libs.versions.ktlint.get()
    kotlin {
        target("app/src/**/*.kt", "platform/*/src/**/*.kt", "connectors/*/src/**/*.kt", "features/*/src/**/*.kt")
        ktlint(ktlintVersion).setEditorConfigPath("$projectDir/.editorconfig")
    }
    kotlinGradle {
        target(
            "*.gradle.kts",
            "app/*.gradle.kts",
            "platform/*/*.gradle.kts",
            "connectors/*/*.gradle.kts",
            "features/*/*.gradle.kts",
        )
        ktlint(ktlintVersion).setEditorConfigPath("$projectDir/.editorconfig")
    }
}

detekt {
    config.setFrom("config/detekt/detekt.yaml")
    buildUponDefaultConfig.set(false)
    source.setFrom(
        "build.gradle.kts",
        "settings.gradle.kts",
        "app/build.gradle.kts",
        "app/src/main/kotlin",
        "app/src/test/kotlin",
        fileTree("platform") {
            include(
                "*/build.gradle.kts",
                "*/src/main/kotlin/**",
                "*/src/test/kotlin/**",
                "*/src/testFixtures/kotlin/**",
            )
        },
        fileTree("connectors") {
            include(
                "*/build.gradle.kts",
                "*/src/main/kotlin/**",
                "*/src/test/kotlin/**",
                "*/src/testFixtures/kotlin/**",
            )
        },
        fileTree("features") {
            include(
                "*/build.gradle.kts",
                "*/src/main/kotlin/**",
                "*/src/test/kotlin/**",
                "*/src/testFixtures/kotlin/**",
            )
        },
    )
}

// Detekt embeds its own compiler; application dependency management must not upgrade it.
configurations.named("detekt") {
    resolutionStrategy.eachDependency {
        if (requested.group == "org.jetbrains.kotlin") {
            useVersion(
                libs.versions.detekt.kotlin
                    .get(),
            )
        }
    }
}

tasks.withType<Detekt>().configureEach {
    exclude("**/generated-sources/**")
}
