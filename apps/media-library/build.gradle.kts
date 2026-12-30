import dev.detekt.gradle.Detekt
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

// Flyway loads database support from the Gradle plugin classloader.
buildscript {
    repositories { mavenCentral() }
    dependencies { classpath("org.flywaydb:flyway-database-postgresql:${libs.versions.flyway.get()}") }
}

plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.spring) apply false
    alias(libs.plugins.spring.boot) apply false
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

subprojects {
    if (childProjects.isNotEmpty()) {
        return@subprojects
    }
    apply(plugin = "org.jetbrains.kotlin.jvm")
    apply(plugin = "org.jetbrains.kotlin.plugin.spring")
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

    extensions.configure<KotlinJvmProjectExtension> {
        compilerOptions {
            javaParameters = true // Spring AI method tools use Java reflection parameter names.
            // Bean Validation reads container constraints such as Set<@NotNull UUID> from JVM type annotations.
            freeCompilerArgs.addAll("-Xjsr305=strict", "-Xemit-jvm-type-annotations")
        }
    }

    dependencies {
        add("implementation", platform(catalog.spring.boot.dependencies))
        add("implementation", platform(catalog.spring.ai.bom))
        add("implementation", catalog.kotlin.reflect)
        add("implementation", catalog.jackson.module.kotlin)
        add("testImplementation", catalog.kotlin.test.junit5)
        add("testRuntimeOnly", catalog.junit.platform.launcher)
    }

    plugins.withId("org.springframework.boot") {
        dependencies {
            add("developmentOnly", platform(catalog.spring.boot.dependencies))
        }
    }

    plugins.withId("java-test-fixtures") {
        dependencies {
            add("testFixturesImplementation", platform(catalog.spring.boot.dependencies))
            add("testFixturesImplementation", platform(catalog.spring.ai.bom))
        }
    }

    tasks.withType<Test>().configureEach {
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
        fileTree(projectDir) {
            for (group in listOf("platform", "connectors", "features")) {
                include("$group/*/build.gradle.kts", "$group/*/src/*/kotlin/**/*.kt")
            }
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
