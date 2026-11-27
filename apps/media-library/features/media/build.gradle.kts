dependencies {
    api(project(":platform:common"))
    implementation(project(":platform:persistence"))
    implementation(project(":features:identity"))
    implementation(libs.spring.boot.starter.webmvc)
    implementation(libs.spring.boot.starter.validation)
}
