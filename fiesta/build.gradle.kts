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
        minSdk = 21
        // Kept at 28 on purpose: avoids newer background/foreground-service restrictions on car units
        targetSdk = 28
        versionCode = (findProperty("fiestaBuild") as String?)?.toIntOrNull() ?: 1
        versionName = "0.1." + ((findProperty("fiestaBuild") as String?) ?: "0")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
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
