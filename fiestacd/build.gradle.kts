import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Fiesta CD — a small USB-CD player for the MG4 head unit, with a floating controls bar.
// Plain Android Views, no AndroidX, no extra libraries: small and quick on a car unit.
// The USB/SCSI CD code is adapted from UCRT (GPL-3.0), so this module is GPL-3.0 too.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "uk.samfox.fiestacd"
    compileSdk = 35

    defaultConfig {
        applicationId = "uk.samfox.fiestacd"
        minSdk = 29 // the Fiesta head unit runs Android 10 (API 29); lets the safety check spot real problems
        // Kept at 28 on purpose: matches the MG4 head unit (Android 9) and avoids newer
        // background/foreground-service restrictions on car units.
        targetSdk = 28
        versionCode = (findProperty("fiestacdBuild") as String?)?.toIntOrNull() ?: 1
        versionName = "0.1." + ((findProperty("fiestacdBuild") as String?) ?: "0")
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
