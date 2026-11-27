import org.springframework.boot.gradle.tasks.run.BootRun

plugins {
    alias(libs.plugins.spring.boot)
    alias(libs.plugins.kover)
}

dependencies {
    implementation(project(":platform:common"))
    implementation(project(":platform:crypto"))
    implementation(project(":platform:persistence"))
    implementation(project(":connectors:http"))
    implementation(project(":connectors:real-debrid"))
    implementation(project(":connectors:tmdb"))
    implementation(project(":features:identity"))
    implementation(project(":features:connections"))
    implementation(project(":features:inventory"))
    implementation(project(":features:identification"))
    implementation(project(":features:media"))
    implementation(project(":features:playback"))
    implementation(project(":features:sync"))

    implementation(libs.spring.boot.starter.actuator)
    implementation(libs.spring.boot.starter.webmvc)
    implementation(libs.micrometer.tracing.bridge.otel)
    implementation(libs.opentelemetry.exporter.otlp)
    implementation(libs.springdoc.openapi.starter.webmvc.ui)
    developmentOnly(libs.spring.boot.devtools)
    developmentOnly(libs.spring.boot.docker.compose)

    testImplementation(testFixtures(project(":features:inventory")))
    testImplementation(testFixtures(project(":features:identification")))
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
}

tasks.named<BootRun>("bootRun") {
    workingDir = rootProject.projectDir
}

val openApiContract = rootProject.file("openapi.json")

tasks.named<Test>("test") {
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
    reports {
        filters {
            excludes { classes("vault.medialibrary.jooq.*") }
        }
    }
}
