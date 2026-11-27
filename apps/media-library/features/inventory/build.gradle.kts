plugins {
    `java-test-fixtures`
}

dependencies {
    api(project(":platform:common"))
    api(project(":platform:persistence"))
    implementation(project(":features:connections"))
    implementation(libs.spring.boot.starter.validation)
    implementation(libs.kotlin.logging.jvm)
}
