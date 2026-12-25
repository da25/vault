dependencies {
    api(project(":platform:common"))
    implementation(project(":platform:persistence"))
    implementation(project(":connectors:simkl"))
    implementation(project(":features:identity"))
    implementation(project(":features:connections"))
    implementation(libs.spring.boot.starter.webmvc)
    implementation(libs.spring.boot.starter.validation)
    implementation(libs.kotlin.logging.jvm)

    testImplementation(libs.mockk.jvm)
    testImplementation(libs.assertj.core)
}
