import org.springframework.boot.gradle.plugin.SpringBootPlugin
import org.springframework.boot.gradle.tasks.run.BootRun

plugins {
    kotlin("jvm") version "2.5.0"
    kotlin("plugin.spring") version "2.5.0"
    kotlin("plugin.serialization") version "2.5.0"
    id("org.springframework.boot") version "4.2.0"
}

group = "dungeonloop"
version = "0.1.0"

kotlin {
    jvmToolchain(21)
}

repositories {
    mavenCentral()
}

dependencies {
    // Spring Boot's BOM as a plain Gradle platform: versions are aligned, but our explicit
    // (newer) Kotlin / kotlinx-serialization versions still win conflict resolution.
    // kotlinx-coroutines: the BOM (4.2.0) manages 1.11.0, the same as our explicit version.
    implementation(platform(SpringBootPlugin.BOM_COORDINATES))
    implementation("org.springframework.boot:spring-boot-starter")
    implementation("org.jetbrains.kotlin:kotlin-reflect")

    implementation("com.anthropic:anthropic-java:3.17.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    implementation("com.github.ajalt.mordant:mordant:3.1.1")

    testImplementation(platform(SpringBootPlugin.BOM_COORDINATES))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testImplementation("org.assertj:assertj-core")
    testImplementation("org.springframework.boot:spring-boot-test")
    testImplementation("org.springframework:spring-test")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}

// Make `./gradlew bootRun` interactive: wire the terminal's stdin into the app.
tasks.named<BootRun>("bootRun") {
    standardInput = System.`in`
}

tasks.bootJar {
    archiveFileName.set("dungeon-loop.jar")
    // Mordant's terminal detection uses JNA: allow its native access (JDK 24+ warns otherwise).
    manifest { attributes("Enable-Native-Access" to "ALL-UNNAMED") }
}

tasks.jar {
    enabled = false
}
