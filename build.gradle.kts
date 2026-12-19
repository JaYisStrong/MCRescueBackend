plugins {
    java
    id("org.springframework.boot") version "3.2.5"
    id("io.spring.dependency-management") version "1.1.5"
}

group = "com.group3"
version = "1.0.0"

java {
    sourceCompatibility = JavaVersion.VERSION_17
}

repositories {
    mavenCentral()
}

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    // Live tracking: STOMP over WebSocket for rider <-> rescuer position streaming.
    implementation("org.springframework.boot:spring-boot-starter-websocket")
    implementation("org.springframework.security:spring-security-crypto:6.2.4")
    implementation("com.microsoft.sqlserver:mssql-jdbc:12.8.2.jre11")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    // Required by Gradle 9 test workers to bootstrap the JUnit Platform.
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<Test> {
    useJUnitPlatform()
}
