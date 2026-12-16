import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Fiesta Home — a calm, three-button car launcher with a built-in USB CD player.
// Plain Android Views, no AndroidX, no extra libraries: small and quick on a 2GB head unit.
// The USB/SCSI CD code is adapted from UCRT (GPL-3.0), so this module is GPL-3.0 too.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "uk.samfox.fiestahome"
    compileSdk = 35

    defaultConfig {
        applicationId = "uk.samfox.fiestahome"
        minSdk = 29 // the Fiesta head unit runs Android 10 (API 29); lets the safety check spot real problems
        // Kept at 28 on purpose: avoids newer background/foreground-service restrictions on car units
        targetSdk = 28
        versionCode = (findProperty("fiestaBuild") as String?)?.toIntOrNull() ?: 1
        versionName = "0.1." + ((findProperty("fiestaBuild") as String?) ?: "0")
    }

    // Signed with the public AOSP platform test-key (keys/platform.p12, same as the Toolkit and
    // Fiesta CD). It used to use a throwaway debug key that changed on every build, which is why
    // updates failed and Fiesta Home had to be uninstalled first. Now every build has the same key.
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
