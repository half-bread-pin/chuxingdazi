plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.visualzyzy.chuxingdazi.accessibilitytest"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.visualzyzy.chuxingdazi.accessibilitytest"
        minSdk = 24
        targetSdk = 34
        versionCode = 1
        versionName = "1"
        manifestPlaceholders["runnerTarget"] = applicationId!!
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

android.sourceSets.named("main") {
    kotlin.directories += "../java/com/visualzyzy/chuxingdazi/a11y/nodes"
    assets.directories += "build/generated/fixtures"
}

val copyFixtures = tasks.register<Copy>("copyFixtures") {
    from("../fixtures/samples.json")
    into(layout.buildDirectory.dir("generated/fixtures"))
}
tasks.named("preBuild").configure { dependsOn(copyFixtures) }

dependencies {
    implementation(libs.androidx.test.runner)
    implementation(libs.junit)
}
