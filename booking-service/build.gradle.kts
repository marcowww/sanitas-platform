dependencies {
    implementation(project(":shared"))
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.postgresql:postgresql")
    // Flyway (spring-boot-starter-flyway + flyway-database-postgresql) is intentionally deferred
    // until RM-24 introduces SQL migrations alongside coordinated Hibernate ddl-auto settings.
    testImplementation("com.h2database:h2")
    testImplementation("org.springframework.boot:spring-boot-starter-data-jpa-test")
}
