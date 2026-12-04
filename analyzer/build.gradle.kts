plugins {
    kotlin("jvm")
    application
}

val springBootVersion: String by project

kotlin {
    jvmToolchain(25)
}

application {
    mainClass.set("lab.pool.analyzer.MainKt")
}

dependencies {
    // Spring은 쓰지 않는다. 판만 Boot의 BOM에 맞춘다(Jackson 3).
    implementation(platform("org.springframework.boot:spring-boot-dependencies:$springBootVersion"))
    implementation("tools.jackson.core:jackson-databind")

    // 단위 테스트는 docs/measurement.md에서 다른 워커가 쓴다(지금은 없다 — scripts/test.sh가 0개로 실패한다).
    testImplementation(platform("org.springframework.boot:spring-boot-dependencies:$springBootVersion"))
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}
