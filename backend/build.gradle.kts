plugins {
    java
    `java-test-fixtures`
    id("org.springframework.boot") version "4.2.0"
    id("io.spring.dependency-management") version "1.1.7"
}

group = "com.examplatform"
version = "0.1.0-SNAPSHOT"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

repositories {
    mavenCentral()
}

val modulithVersion = "2.2.0"
val shedlockVersion = "7.12.0"
val bucket4jVersion = "8.23.0"
val minioVersion = "9.0.4"
val archunitVersion = "1.5.1"

dependencyManagement {
    imports {
        mavenBom("org.springframework.modulith:spring-modulith-bom:$modulithVersion")
    }
}

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-data-redis")
    implementation("org.springframework.boot:spring-boot-starter-kafka")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.springframework.boot:spring-boot-starter-websocket")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    // Tracing (ARCHITECTURE §7.4, approved in production readiness): Micrometer Tracing over OpenTelemetry with
    // OTLP span export. Metrics stay on the Prometheus registry; OTLP metrics export is switched off in config.
    implementation("org.springframework.boot:spring-boot-starter-opentelemetry")
    implementation("org.springframework.security:spring-security-oauth2-jose")
    implementation("org.flywaydb:flyway-database-postgresql")
    // Annotations only (@ApplicationModule, @NamedInterface). The event publication registry is deliberately absent (AD-18).
    implementation("org.springframework.modulith:spring-modulith-api")
    implementation("net.javacrumbs.shedlock:shedlock-spring:$shedlockVersion")
    implementation("net.javacrumbs.shedlock:shedlock-provider-redis-spring:$shedlockVersion")
    implementation("com.bucket4j:bucket4j_jdk17-core:$bucket4jVersion")
    implementation("com.bucket4j:bucket4j_jdk17-lettuce:$bucket4jVersion")
    implementation("io.minio:minio:$minioVersion")
    // Compile scope: the outbox relay uses PGConnection for LISTEN/NOTIFY (AD-2).
    implementation("org.postgresql:postgresql")
    runtimeOnly("io.micrometer:micrometer-registry-prometheus")

    constraints {
        // Security review (production readiness): kafka-clients 4.4.0 brings lz4-java 1.11.2 (CVE-2026-106451, HIGH).
        // Patch release of the same line; drop this once kafka-clients ships 1.11.4 or later.
        implementation("at.yawk.lz4:lz4-java:1.11.4") {
            because("CVE-2026-106451 is fixed in 1.11.4")
        }
    }

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.security:spring-security-test")
    testImplementation("org.springframework.modulith:spring-modulith-starter-test")
    testImplementation("org.springframework.modulith:spring-modulith-docs")
    testImplementation("com.tngtech.archunit:archunit-junit5:$archunitVersion")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

testing {
    suites {
        named<JvmTestSuite>("test") {
            useJUnitJupiter()
        }
        register<JvmTestSuite>("integrationTest") {
            useJUnitJupiter()
            dependencies {
                implementation(project())
                implementation(testFixtures(project()))
                implementation("org.springframework.boot:spring-boot-starter-test")
                implementation("org.springframework.boot:spring-boot-testcontainers")
                implementation("org.springframework.security:spring-security-test")
                implementation("org.springframework.modulith:spring-modulith-starter-test")
                implementation("org.testcontainers:testcontainers-junit-jupiter")
                implementation("org.testcontainers:testcontainers-postgresql")
                implementation("org.testcontainers:testcontainers-kafka")
                implementation("org.testcontainers:testcontainers-minio")
                implementation("org.awaitility:awaitility")
                runtimeOnly("org.junit.platform:junit-platform-launcher")
            }
            targets.all {
                testTask.configure {
                    shouldRunAfter(tasks.named("test"))
                    systemProperty("repo.root", rootDir.parentFile.absolutePath)
                }
            }
        }
    }
}

// Integration tests see main + its runtime deps (Spring, Kafka, Redis clients, MinIO SDK).
configurations["integrationTestImplementation"].extendsFrom(configurations.implementation.get())
configurations["integrationTestRuntimeOnly"].extendsFrom(configurations.runtimeOnly.get())

tasks.named("check") {
    dependsOn(testing.suites.named("integrationTest"))
}

tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.addAll(listOf("-parameters", "-Xlint:all,-processing,-serial,-classfile", "-Werror"))
}

// Tests must be hermetic: never inherit machine-wide Spring/app connection variables (e.g. another project's DB_URL).
val leakedEnvPrefixes = listOf("SPRING_", "DB_", "REDIS_", "KAFKA_", "S3_", "JWT_", "APP_")

tasks.withType<Test>().configureEach {
    systemProperty("user.timezone", "UTC")
    environment = environment.filterKeys { key -> leakedEnvPrefixes.none { key.startsWith(it) } }
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

tasks.named<org.springframework.boot.gradle.tasks.run.BootRun>("bootRun") {
    systemProperty("user.timezone", "UTC")
}

tasks.named<org.springframework.boot.gradle.tasks.bundling.BootJar>("bootJar") {
    archiveFileName = "app.jar"
}
