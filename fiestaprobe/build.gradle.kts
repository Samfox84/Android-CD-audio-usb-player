import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Fiesta Probe — a small diagnostics app for the Fiesta head unit (K2401, Allwinner A133).
// Shows what the unit really is (Android version, build type, signing keys, root), tries to switch on
// ADB over WiFi, and shows Fiesta Home's crash log. Signed with the PUBLIC AOSP platform test key
// (keys/platform.p12, CN=Android): if the head unit's own system is signed with that same key, the
// probe gets system-level permissions. This key is public, not a secret.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "uk.samfox.fiestaprobe"
    compileSdk = 35

    defaultConfig {
        applicationId = "uk.samfox.fiestaprobe"
        minSdk = 29 // the Fiesta head unit runs Android 10 (API 29); lets the safety check spot real problems
        targetSdk = 28
        versionCode = (findProperty("probeBuild") as String?)?.toIntOrNull() ?: 1
        versionName = "0.2." + ((findProperty("probeBuild") as String?) ?: "0")
    }

    // "plain": installs on anything. "system": also runs as the Android system user, which only
    // installs if the unit's system is signed with the public AOSP platform key.
    flavorDimensions += "mode"
    productFlavors {
        create("plain") { dimension = "mode" }
        create("system") { dimension = "mode"; applicationIdSuffix = ".sys" }
    }

    signingConfigs {
        create("platform") {
            storeFile = file("keys/platform.p12")
            storeType = "PKCS12"
            storePassword = "android"
            keyAlias = "platform"
            keyPassword = "android"
            enableV1Signing = true
            enableV2Signing = true
        }
    }
    buildTypes {
        getByName("debug") { signingConfig = signingConfigs.getByName("platform") }
        release { isMinifyEnabled = false; signingConfig = signingConfigs.getByName("platform") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint { checkReleaseBuilds = false; abortOnError = false }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}
