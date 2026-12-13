// 我的出行搭子 · 根构建脚本
// 版本以 gradle/libs.versions.toml 为准：AGP 9.1.1 + Gradle 9.3.1 + Kotlin 2.2.10，
// compileSdk 37 / targetSdk 34。AGP 9 内置 Kotlin，不再单独应用 kotlin.android 插件。
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
}
