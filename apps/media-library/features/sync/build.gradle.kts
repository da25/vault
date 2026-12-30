dependencies {
    implementation(libs.spring.tx)
    api(project(":platform:infrastructure"))
    api(project(":features:inventory"))
    api(project(":features:identification"))
    implementation(project(":features:identity"))
    implementation(project(":features:connections"))
    api(libs.temporal.sdk)
    // Temporal loads Kotlin method reference support at runtime for Async.function.
    runtimeOnly(libs.temporal.kotlin)
    implementation(libs.temporal.spring.boot.autoconfigure)
    implementation(libs.spring.boot.starter.actuator)
    implementation(libs.spring.boot.starter.webmvc)
    implementation(libs.spring.boot.starter.validation)
    implementation(libs.kotlin.logging.jvm)

    testImplementation(libs.temporal.testing)
    testImplementation(libs.temporal.testing) {
        capabilities { requireCapability("io.temporal:temporal-testing-junit5") }
    }
    testImplementation(libs.mockk.jvm)
    testImplementation(libs.assertj.core)
    testImplementation(libs.junit.jupiter.params)
}
