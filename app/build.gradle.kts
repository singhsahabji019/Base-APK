plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.baseapk"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.baseapk"
        minSdk = 23
        targetSdk = 35
        versionCode = 2
        versionName = "1.1"
    }
    signingConfigs {
        getByName("debug")
    }
    buildTypes {
        getByName("release") {
            // Temporary test signing only. Replace with a private release keystore before production.
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}
