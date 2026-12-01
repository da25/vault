dependencies {
    api(project(":platform:common"))
    implementation(libs.spring.boot.starter.validation)

    testImplementation(libs.spring.boot.starter.restclient.test)
    testImplementation(libs.wiremock.standalone)
}
