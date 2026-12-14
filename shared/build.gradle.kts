plugins {
    `java-library`
}

dependencies {
    api("tools.jackson.core:jackson-databind")
    api("jakarta.validation:jakarta.validation-api")
    compileOnly("org.slf4j:slf4j-api")
    compileOnly("jakarta.servlet:jakarta.servlet-api")
    compileOnly("org.apache.kafka:kafka-clients")

    testImplementation("org.slf4j:slf4j-api")
    testImplementation("jakarta.servlet:jakarta.servlet-api")
    testImplementation("org.apache.kafka:kafka-clients")
    testRuntimeOnly("ch.qos.logback:logback-classic")
}
