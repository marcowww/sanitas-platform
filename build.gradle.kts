import io.spring.gradle.dependencymanagement.dsl.DependencyManagementExtension

plugins {
    java
    id("org.springframework.boot") version "4.2.1" apply false
    id("io.spring.dependency-management") version "1.1.7" apply false
}

val springBootVersion = "4.2.1"

allprojects {
    group = "com.healthcare.staffing"
    version = "1.0.0"

    repositories {
        mavenCentral()
    }
}

subprojects {
    apply(plugin = "java")
    apply(plugin = "io.spring.dependency-management")

    java {
        toolchain {
            languageVersion.set(JavaLanguageVersion.of(25))
        }
    }

    configure<DependencyManagementExtension> {
        imports {
            mavenBom("org.springframework.boot:spring-boot-dependencies:$springBootVersion")
        }
    }

    dependencies {
        testImplementation("org.junit.jupiter:junit-jupiter")
        testImplementation("org.mockito:mockito-core")
        testImplementation("org.mockito:mockito-junit-jupiter")
        testRuntimeOnly("org.junit.platform:junit-platform-launcher")

        constraints {
            // Remediate transitive CVEs in kafka-clients 4.2.2 compression codecs across all modules/test classpaths:
            // CVE-2026-106449 / CVE-2026-106450 / CVE-2026-106451 (fixed >= 1.11.4)
            implementation("at.yawk.lz4:lz4-java:1.16.0") {
                because("Fixes GHSA-343h-94h5-c4wr, GHSA-gm45-99xc-r7wv, GHSA-mcr4-qmvw-px4g in kafka-clients transitive lz4-java 1.11.2")
            }
            testImplementation("at.yawk.lz4:lz4-java:1.16.0")
            // CVE-2026-93451 / CVE-2026-108106 / CVE-2026-116590 (fixed >= 1.1.10.9)
            implementation("org.xerial.snappy:snappy-java:1.1.10.13") {
                because("Fixes GHSA-gwq9-9ffj-mvrv, GHSA-q233-g92q-qxp6, GHSA-xqrx-qh46-34m7 in kafka-clients transitive snappy-java 1.1.10.7")
            }
            testImplementation("org.xerial.snappy:snappy-java:1.1.10.13")
        }
    }

    tasks.withType<Test> {
        useJUnitPlatform()
    }
}

// Configure all Spring Boot services consistently (including local-only dev-auth-server)
configure(subprojects.filter {
    it.name in listOf(
        "booking-service",
        "carer-service",
        "view-maintenance-service",
        "read-api-service",
        "booking-orchestration-service",
        "invitation-service",
        "dev-auth-server"
    )
}) {
    apply(plugin = "org.springframework.boot")

    dependencies {
        implementation("org.springframework.boot:spring-boot-starter")
        implementation("org.springframework.boot:spring-boot-starter-webmvc")
        implementation("org.springframework.boot:spring-boot-starter-actuator")
        testImplementation("org.springframework.boot:spring-boot-starter-test")
        testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    }
}

// Configure OIDC JWT Resource Server security on all HTTP-exposed business services (RM-14 / #11)
configure(subprojects.filter {
    it.name in listOf(
        "booking-service",
        "carer-service",
        "read-api-service",
        "booking-orchestration-service",
        "invitation-service"
    )
}) {
    dependencies {
        implementation("org.springframework.boot:spring-boot-starter-security-oauth2-resource-server")
        testImplementation("org.springframework.boot:spring-boot-starter-security-test")
        testImplementation("org.springframework.boot:spring-boot-starter-security-oauth2-resource-server-test")
    }
}

// Configure Kafka only on services that produce or consume domain events
configure(subprojects.filter {
    it.name in listOf("booking-service", "carer-service", "view-maintenance-service", "invitation-service")
}) {
    dependencies {
        implementation("org.springframework.boot:spring-boot-starter-kafka")
        testImplementation("org.springframework.boot:spring-boot-starter-kafka-test")
    }
}
