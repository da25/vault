import org.springframework.boot.gradle.tasks.run.BootRun

plugins {
    alias(libs.plugins.spring.boot)
    alias(libs.plugins.kover)
}

dependencies {
    implementation(libs.kotlin.logging.jvm)
    implementation(project(":platform:persistence"))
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
