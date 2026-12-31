dependencies {
    implementation(libs.spring.tx)
    implementation(project(":platform:infrastructure"))
    implementation(project(":platform:persistence"))
    implementation(project(":features:inventory"))
    implementation(project(":features:identity"))
    implementation(libs.spring.boot.starter.webmvc)
    implementation(libs.spring.boot.starter.validation)
}
