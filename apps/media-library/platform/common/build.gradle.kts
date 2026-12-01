dependencies {
    api(libs.spring.web)
    api(libs.jackson.databind)
    api(libs.tink)
    api(libs.spring.boot.starter.restclient)
    implementation(libs.spring.boot.starter)
    implementation(libs.spring.boot.starter.validation)
    implementation(libs.spring.boot.starter.webclient)

    testImplementation(libs.assertj.core)
}
