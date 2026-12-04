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
        versionCode = 12
        versionName = "0.1.11-prototype"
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
    // A numeric-only Tesseract 5 pipeline is used for the fixed game counters.
    implementation("cz.adaptech.tesseract4android:tesseract4android-openmp:4.9.0")
    testImplementation("junit:junit:4.13.2")
}
