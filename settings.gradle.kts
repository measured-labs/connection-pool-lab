pluginManagement {
    val kotlinVersion: String by settings
    val springBootVersion: String by settings
    plugins {
        kotlin("jvm") version kotlinVersion
        kotlin("plugin.spring") version kotlinVersion
        id("org.springframework.boot") version springBootVersion
    }
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
}

rootProject.name = "connection-pool-lab"

// app: 빠른 조회와 느린 조회가 연결 풀 하나를 함께 쓰는 서비스 · analyzer: 실행 기록에서 지표를 내는 분석기(Spring 없음)
include("app", "analyzer")
