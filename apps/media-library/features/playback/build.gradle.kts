dependencies {
    api(project(":platform:common"))
    implementation(project(":platform:crypto"))
    implementation(project(":platform:persistence"))
    implementation(project(":features:identity"))
    implementation(project(":features:connections"))
    implementation(libs.spring.boot.starter.webmvc)
    implementation(libs.spring.boot.starter.validation)
    implementation(libs.swagger.annotations.jakarta)
    implementation(libs.kotlin.logging.jvm)
}
