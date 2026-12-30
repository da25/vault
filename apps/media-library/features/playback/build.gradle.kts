dependencies {
    implementation(project(":platform:infrastructure"))
    implementation(project(":platform:persistence"))
    implementation(project(":features:inventory"))
    implementation(project(":features:identity"))
    implementation(project(":features:connections"))
    implementation(libs.spring.boot.starter.webmvc)
    implementation(libs.spring.boot.starter.validation)
    implementation(libs.swagger.annotations.jakarta)
    implementation(libs.kotlin.logging.jvm)
}
