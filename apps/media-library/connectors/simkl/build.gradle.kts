dependencies {
    api(project(":platform:infrastructure"))
    implementation(libs.spring.boot.starter.restclient)
    implementation(libs.nimbus.oauth2)
    implementation(libs.spring.boot.starter.validation)
    implementation(libs.resilience4j.ratelimiter)
    implementation(libs.kotlin.logging.jvm)

    testImplementation(libs.spring.boot.starter.restclient.test)
    testImplementation(libs.wiremock.standalone)
}
