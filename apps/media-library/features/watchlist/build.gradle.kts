dependencies {
    implementation(libs.spring.tx)
    implementation(project(":features:library"))
    implementation(project(":features:catalog"))
    implementation(libs.guava)
    constraints {
        implementation("com.google.errorprone:error_prone_annotations:2.48.0") {
            because("Align Guava annotations with the verified runtime version")
        }
    }
    implementation(project(":platform:infrastructure"))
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
