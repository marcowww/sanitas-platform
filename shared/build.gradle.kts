plugins {
    `java-library`
}

dependencies {
    api("tools.jackson.core:jackson-databind")
    api("jakarta.validation:jakarta.validation-api")
    compileOnly("org.slf4j:slf4j-api")
    compileOnly("jakarta.servlet:jakarta.servlet-api")
    compileOnly("org.apache.kafka:kafka-clients")
    compileOnly("org.springframework:spring-webmvc")
    compileOnly("org.springframework.security:spring-security-config")
    compileOnly("org.springframework.security:spring-security-web")
    compileOnly("org.springframework.security:spring-security-oauth2-resource-server")
    compileOnly("org.springframework.security:spring-security-oauth2-jose")

    testImplementation("org.slf4j:slf4j-api")
    testImplementation("jakarta.servlet:jakarta.servlet-api")
    testImplementation("org.apache.kafka:kafka-clients")
    testImplementation("org.springframework:spring-webmvc")
    testImplementation("org.springframework.security:spring-security-config")
    testImplementation("org.springframework.security:spring-security-web")
    testImplementation("org.springframework.security:spring-security-oauth2-resource-server")
    testImplementation("org.springframework.security:spring-security-oauth2-jose")
    testImplementation("org.springframework:spring-test")
    testRuntimeOnly("ch.qos.logback:logback-classic")
}
