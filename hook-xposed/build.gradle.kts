import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.prismkit.toolbox.hook"
    compileSdk = 37
    compileSdkMinor = 1

    defaultConfig {
        minSdk = 31
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
    }
}

dependencies {
    // Isolated LSPosed module boundary: never depend on Compose or :core:ui
    implementation(project(":core:model"))
    testImplementation(libs.junit)
}
