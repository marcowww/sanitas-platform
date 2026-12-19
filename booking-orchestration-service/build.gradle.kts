val resilience4jVersion = "2.4.0"

dependencyManagement {
    imports {
        mavenBom("io.github.resilience4j:resilience4j-bom:$resilience4jVersion")
        mavenBom("org.springframework.cloud:spring-cloud-contract-dependencies:5.0.3")
    }
}

dependencies {
    implementation(project(":shared"))
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-aspectj")

    // HTTP client and OAuth2 client_credentials M2M token acquisition for Dual-JWT S2S calls
    implementation("org.springframework.boot:spring-boot-starter-webclient")
    implementation("org.springframework.boot:spring-boot-starter-security-oauth2-client")

    // Circuit breaker and retry (Spring Boot 4 integration; omitted from resilience4j-bom 2.4.0)
    implementation("io.github.resilience4j:resilience4j-spring-boot4:$resilience4jVersion")
    implementation("io.github.resilience4j:resilience4j-circuitbreaker")
    implementation("io.github.resilience4j:resilience4j-retry")

    testImplementation("org.springframework.cloud:spring-cloud-contract-wiremock")
}
