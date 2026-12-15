plugins {
    kotlin("jvm") version "2.2.10"
    kotlin("plugin.serialization") version "2.2.10"
}

version = "0.1.0"

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(17))
    }
}

dependencies {
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    api("org.java-websocket:Java-WebSocket:1.5.6")
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1")
    // HTTP 传输统一走 OkHttp（THIRD-PARTY.md 有记账）。Android 自带，桌面彩排台跟手机同一条代码
    api("com.squareup.okhttp3:okhttp:4.12.0")

    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.10.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    // 扣子积分止损（2026-12-15）：测试 JVM 禁真出网（core 的 assertRealAiNetworkAllowed() 看这个属性）。
    // 单测一律注假 transport —— CozeProviderTest/ProvidersStreamTest 本来就是这么写的
    systemProperty("carpet.demo.blockRealAi", "1")
    testLogging {
        events("passed", "failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
