dependencies {
    api(project(":platform:common"))
    implementation(libs.spring.boot.starter.restclient)
    implementation(libs.spring.boot.starter.oauth2.client)
    implementation(libs.spring.boot.starter.validation)
    implementation(libs.resilience4j.ratelimiter)
    implementation(libs.resilience4j.micrometer)
    implementation(libs.kotlin.logging.jvm)

    testImplementation(libs.spring.boot.starter.restclient.test)
    testImplementation(libs.wiremock.standalone)
}
