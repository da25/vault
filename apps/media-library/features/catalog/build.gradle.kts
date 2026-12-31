dependencies {
    implementation(libs.jackson.databind)
    implementation(libs.spring.context)
    implementation(libs.spring.tx)
    implementation(project(":platform:persistence"))
}
