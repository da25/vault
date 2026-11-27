dependencies {
    api(project(":platform:common"))
    implementation(project(":connectors:http"))
    implementation(libs.spring.boot.starter.validation)

    testImplementation(libs.spring.boot.starter.restclient.test)
    testImplementation(libs.wiremock.standalone)
}
