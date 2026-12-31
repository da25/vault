plugins {
    `java-test-fixtures`
}

dependencies {
    implementation(libs.spring.tx)
    implementation(project(":connectors:tmdb"))
    implementation(project(":features:catalog"))
    api(project(":platform:infrastructure"))
    implementation(project(":platform:persistence"))
    api(project(":features:inventory"))
    implementation(project(":features:connections"))
    implementation(libs.spring.ai.starter.model.openai)
    implementation(libs.spring.ai.starter.model.google.genai)
    implementation(libs.json.schema.validator)
    implementation(libs.spring.boot.starter.validation)
    implementation(libs.kotlin.logging.jvm)

    testFixturesImplementation(testFixtures(project(":features:inventory")))

    testImplementation(libs.temporal.sdk)
    testImplementation(libs.spring.boot.starter.restclient.test)
    testImplementation(libs.spring.boot.starter.validation.test)
    testImplementation(libs.wiremock.standalone)
    testImplementation(libs.mockk.jvm)
}
