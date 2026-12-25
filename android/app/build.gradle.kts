plugins {
    id("com.android.application")
    id("kotlin-android")
    // The Flutter Gradle Plugin must be applied after the Android and Kotlin Gradle plugins.
    id("dev.flutter.flutter-gradle-plugin")
}

android {
    namespace = "com.kilagbe.fakegps"
    compileSdk = flutter.compileSdkVersion
    ndkVersion = flutter.ndkVersion

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = JavaVersion.VERSION_17.toString()
    }

    defaultConfig {
        applicationId = "com.kilagbe.fakegps"
        minSdk = 26
        targetSdk = flutter.targetSdkVersion
        versionCode = flutter.versionCode
        versionName = flutter.versionName
    }

    signingConfigs {
        create("release") {
            // Permanent release keystore from CI secrets (never committed).
            // Same signature every build: updates install over the old
            // app, no uninstall needed.
            storeFile = file(System.getenv("KEYSTORE_PATH") ?: "missing-release-keystore.p12")
            storePassword = System.getenv("KEYSTORE_PASSWORD")?.trim()
            keyAlias = System.getenv("KEY_ALIAS")?.trim() ?: "fakegps"
            keyPassword = (System.getenv("KEY_PASSWORD") ?: System.getenv("KEYSTORE_PASSWORD"))?.trim()
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = signingConfigs.getByName("release")
        }
    }
}

flutter {
    source = "../.."
}

dependencies {
    implementation("com.google.android.gms:play-services-location:21.3.0")
}
