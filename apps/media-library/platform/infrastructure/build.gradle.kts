dependencies {
    api(libs.spring.web)
    implementation(libs.jackson.databind)
    implementation(libs.tink)
    implementation(libs.spring.boot.starter.restclient)
    implementation(libs.resilience4j.micrometer)
    implementation(libs.resilience4j.ratelimiter)
    implementation(libs.spring.boot.starter)
    implementation(libs.spring.boot.starter.validation)
    implementation(libs.spring.boot.starter.webclient)

    api(libs.micrometer.core)
    testImplementation(libs.spring.test)
    testImplementation(libs.assertj.core)
}
