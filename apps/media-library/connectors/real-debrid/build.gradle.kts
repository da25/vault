dependencies {
    api(project(":platform:common"))
    implementation(project(":platform:crypto"))
    implementation(project(":platform:persistence"))
    implementation(project(":connectors:http"))
    implementation(project(":features:identity"))
    implementation(project(":features:connections"))
    implementation(libs.resilience4j.ratelimiter)
    implementation(libs.resilience4j.micrometer)
    implementation(libs.spring.boot.starter.webmvc)
    implementation(libs.spring.boot.starter.validation)
    implementation(libs.swagger.annotations.jakarta)
    implementation(libs.kotlin.logging.jvm)

    testImplementation(libs.spring.boot.starter.restclient.test)
    testImplementation(libs.spring.boot.starter.validation.test)
    testImplementation(libs.wiremock.standalone)
    testImplementation(libs.mockk.jvm)
}
