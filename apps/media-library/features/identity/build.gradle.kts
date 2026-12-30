dependencies {
    implementation(libs.spring.tx)
    implementation(project(":platform:persistence"))
    // AppPrincipal extends DefaultOidcUser. Login and filter configuration stay here.
    api(libs.spring.security.oauth2.core)
    implementation(libs.spring.boot.starter.security)
    implementation(libs.spring.boot.starter.oauth2.client)
    implementation(libs.spring.boot.starter.webmvc)
    implementation(libs.swagger.annotations.jakarta)
    implementation(libs.kotlin.logging.jvm)
}
