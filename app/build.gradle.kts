plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.dev129.phoneagent"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.dev129.phoneagent"
        minSdk = 26
        targetSdk = 34
        versionCode = 10
        versionName = "0.5.5"
    }

    buildTypes {
        release {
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

// No third-party dependencies: the app uses only the Android framework (HttpURLConnection, org.json).
