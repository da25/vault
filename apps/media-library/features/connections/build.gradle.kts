dependencies {
    api(project(":platform:common"))
    api(project(":platform:persistence"))
    implementation(project(":features:identity"))
    implementation(libs.spring.boot.starter.webmvc)
    implementation(libs.spring.boot.starter.validation)
    implementation(libs.swagger.annotations.jakarta)
    implementation(libs.kotlin.logging.jvm)

    testImplementation(libs.mockk.jvm)
    testImplementation(libs.assertj.core)
}
