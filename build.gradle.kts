plugins {
    base
    // 12-09 工具链升级（方案 A）：Kotlin 2.2.10（AGP 9.4 内置 Kotlin 捆绑的就是这个版本），
    // AGP 9.4.0（max API 37，material3 1.5/Compose 1.13 要 compileSdk 37），Gradle 9.6.1。
    kotlin("jvm") version "2.2.10" apply false
    kotlin("plugin.serialization") version "2.2.10" apply false
    // Compose 编译器自 Kotlin 2.0 起并进 Kotlin 发布流，版本跟 Kotlin 一致，不再有 1.5.x 那套对照表
    kotlin("plugin.compose") version "2.2.10" apply false
    id("com.android.application") version "9.4.0" apply false
    // Room 的注解处理器走 KSP2（2.3.x 起版本号不再绑 Kotlin）。AGP 9/Kotlin 2.3+ 下 KSP1 不可用
    id("com.google.devtools.ksp") version "2.2.10-2.0.2" apply false
}
