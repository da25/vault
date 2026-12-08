dependencies {
    api(project(":platform:common"))
    api(project(":features:inventory"))
    api(project(":features:identification"))
    implementation(project(":features:identity"))
    implementation(project(":features:connections"))
    api(libs.temporal.spring.boot.starter) {
        // The starter includes its embedded test server; keep that out of the deployed application.
        exclude(group = "io.temporal", module = "temporal-testing")
    }
    api(libs.temporal.kotlin)
    implementation(libs.spring.boot.starter.actuator)
    implementation(libs.spring.boot.starter.webmvc)
    implementation(libs.spring.boot.starter.validation)
    implementation(libs.kotlin.logging.jvm)

    testImplementation(testFixtures(project(":features:inventory")))
    testImplementation(testFixtures(project(":features:identification")))
    testImplementation(libs.temporal.testing)
    testImplementation(libs.temporal.testing) {
        capabilities { requireCapability("io.temporal:temporal-testing-junit5") }
    }
    testImplementation(libs.mockk.jvm)
    testImplementation(libs.assertj.core)
    testImplementation(libs.junit.jupiter.params)
}
