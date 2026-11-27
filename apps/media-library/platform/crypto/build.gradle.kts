dependencies {
    api(project(":platform:common"))
    api(libs.tink)
    implementation(libs.spring.boot.starter)
    implementation(libs.spring.boot.starter.validation)

    testImplementation(libs.assertj.core)
}
