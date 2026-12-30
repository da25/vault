dependencies {
    implementation(libs.spring.tx)
    implementation(project(":platform:infrastructure"))
    // ServiceProvider is generated from PostgreSQL and shared by account contracts.
    api(project(":platform:persistence"))
    implementation(project(":features:identity"))
    implementation(libs.spring.boot.starter.webmvc)
    implementation(libs.spring.boot.starter.validation)
    implementation(libs.swagger.annotations.jakarta)
    implementation(libs.kotlin.logging.jvm)

    testImplementation(libs.mockk.jvm)
    testImplementation(libs.assertj.core)
}
