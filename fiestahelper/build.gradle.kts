import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Fiesta Helper - a tiny, invisible app that keeps a few of NWD's own car settings the way we want.
// targetSdk 22 ON PURPOSE: Android only lets apps built for 5.1 or older (or system apps) write NWD's
// custom Settings.System keys. The Toolkit and Fiesta Home are built for 9 and were refused
// ("You cannot keep your settings in the secure settings", 16 Dec log), and an installed app can't be
// moved down below 23, so this job lives in its own small app.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "uk.samfox.fiestahelper"
    compileSdk = 35

    defaultConfig {
        applicationId = "uk.samfox.fiestahelper"
        minSdk = 21
        targetSdk = 22
        versionCode = (findProperty("fiestahelperBuild") as String?)?.toIntOrNull() ?: 1
        versionName = "0.1." + ((findProperty("fiestahelperBuild") as String?) ?: "0")
    }

    // Signed with the public AOSP platform test-key (keys/platform.p12) — the same key the MG4's
    // own system apps use. A matching signature is what lets the floating bar sit over everything
    // and the app behave as a system app. This key is public (CN=Android), not a secret.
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
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("platform")
        }
        getByName("debug") {
            signingConfig = signingConfigs.getByName("platform")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}
