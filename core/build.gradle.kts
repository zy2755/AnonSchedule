import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.multiplatform")
    id("org.jetbrains.kotlin.plugin.serialization")
}

/**
 * 跨平台数据层。
 *
 * 当前只放与平台无关的数据模型（Model.kt），后续逐步迁入 CourseLogic / TodoLogic 等纯逻辑。
 * iOS 目标暂不声明：Kotlin/Native 的 Apple 目标只能在 macOS 上编译，等有 Mac 环境再加
 * iosArm64() / iosSimulatorArm64()，本模块结构无需改动。
 */
kotlin {
    androidTarget {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
        }
    }
}

android {
    namespace = "com.anon.schedule.core"
    compileSdk = 37

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
