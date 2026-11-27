plugins {
    `java-test-fixtures`
}

dependencies {
    api(project(":platform:common"))
    api(project(":platform:persistence"))
    api(project(":features:inventory"))
    implementation(project(":features:connections"))
    api(libs.spring.ai.starter.model.openai)
    api(libs.spring.ai.starter.model.google.genai)
    implementation(libs.json.schema.validator)
    implementation(libs.spring.boot.starter.validation)
    implementation(libs.kotlin.logging.jvm)

    testFixturesApi(testFixtures(project(":features:inventory")))

    testImplementation(project(":connectors:tmdb"))
    testImplementation(libs.temporal.sdk)
    testImplementation(libs.spring.boot.starter.restclient.test)
    testImplementation(libs.spring.boot.starter.validation.test)
    testImplementation(libs.wiremock.standalone)
    testImplementation(libs.mockk.jvm)
}
