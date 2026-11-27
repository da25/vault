dependencies {
    api(project(":platform:common"))
    implementation(project(":platform:persistence"))
    api(libs.spring.boot.starter.security)
    api(libs.spring.boot.starter.oauth2.client)
    api(libs.spring.boot.starter.session.jdbc)
    implementation(libs.spring.boot.starter.webmvc)
    implementation(libs.swagger.annotations.jakarta)
    implementation(libs.kotlin.logging.jvm)
}
