dependencies {
    implementation(libs.spring.tx)
    implementation(libs.spring.boot.starter.restclient)
    api(project(":platform:infrastructure"))
    implementation(project(":platform:persistence"))
    implementation(project(":features:connections"))
    implementation(libs.resilience4j.ratelimiter)
    implementation(libs.spring.boot.starter.validation)
    implementation(libs.kotlin.logging.jvm)

    testImplementation(libs.spring.boot.starter.restclient.test)
    testImplementation(libs.spring.boot.starter.validation.test)
    testImplementation(libs.wiremock.standalone)
    testImplementation(libs.mockk.jvm)
}
