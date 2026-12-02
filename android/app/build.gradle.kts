plugins {
    id("com.android.application")
}

android {
    namespace = "com.m1stor.hhtmobile"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.m1stor.hhtmobile"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0-prototype"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    signingConfigs {
        create("devUpdate") {
            val keystorePath = System.getenv("HHT_DEBUG_KEYSTORE_PATH")
            if (!keystorePath.isNullOrBlank()) {
                storeFile = file(keystorePath)
                storePassword = System.getenv("HHT_DEBUG_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("HHT_DEBUG_KEY_ALIAS")
                keyPassword = System.getenv("HHT_DEBUG_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            if (!System.getenv("HHT_DEBUG_KEYSTORE_PATH").isNullOrBlank()) {
                signingConfig = signingConfigs.getByName("devUpdate")
            }
        }
        release {
            isMinifyEnabled = false
        }
    }
}

dependencies {
    // Bundled model: OCR works offline immediately after installation.
    implementation("com.google.mlkit:text-recognition:16.0.1")
    testImplementation("junit:junit:4.13.2")
}
