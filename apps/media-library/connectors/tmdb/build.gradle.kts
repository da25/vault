dependencies {
    implementation(libs.kotlin.logging.jvm)
    implementation(libs.spring.boot.starter.restclient)
    implementation(project(":platform:infrastructure"))

    testImplementation(libs.spring.boot.starter.restclient.test)
    testImplementation(libs.wiremock.standalone)
}
