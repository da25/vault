plugins {
    `java-test-fixtures`
}

dependencies {
    implementation(libs.spring.tx)
    implementation(project(":platform:persistence"))
    api(project(":features:connections"))
    implementation(libs.spring.boot.starter.validation)
    implementation(libs.kotlin.logging.jvm)
}
