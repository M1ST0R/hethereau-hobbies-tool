plugins {
    id("com.android.application")
}

val resolvedVersionName = providers.gradleProperty("hhtVersionName").orElse("1.0.0").get()
val resolvedVersionCode = providers.gradleProperty("hhtVersionCode").orElse("100").get().toInt()

android {
    namespace = "com.m1stor.hhtmobile"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.m1stor.hhtmobile"
        minSdk = 26
        targetSdk = 36
        versionCode = resolvedVersionCode
        versionName = resolvedVersionName
    }

    buildFeatures {
        buildConfig = true
    }

    flavorDimensions += "distribution"
    productFlavors {
        create("dev") {
            dimension = "distribution"
            applicationIdSuffix = ".debug"
            // CI already supplies a unique *-dev.N+sha version. Add the suffix
            // only for local builds that still use the plain base version.
            if (!resolvedVersionName.contains("-dev")) {
                versionNameSuffix = "-dev"
            }
            buildConfigField("boolean", "IS_DEV_BUILD", "true")
        }
        create("stable") {
            dimension = "distribution"
            buildConfigField("boolean", "IS_DEV_BUILD", "false")
        }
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
        create("stableRelease") {
            val keystorePath = System.getenv("HHT_ANDROID_RELEASE_KEYSTORE_PATH")
            if (!keystorePath.isNullOrBlank()) {
                storeFile = file(keystorePath)
                storePassword = System.getenv("HHT_ANDROID_RELEASE_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("HHT_ANDROID_RELEASE_KEY_ALIAS")
                keyPassword = System.getenv("HHT_ANDROID_RELEASE_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            versionNameSuffix = "-debug"
            if (!System.getenv("HHT_DEBUG_KEYSTORE_PATH").isNullOrBlank()) {
                signingConfig = signingConfigs.getByName("devUpdate")
            }
        }
        release {
            isMinifyEnabled = false
            if (!System.getenv("HHT_ANDROID_RELEASE_KEYSTORE_PATH").isNullOrBlank()) {
                signingConfig = signingConfigs.getByName("stableRelease")
            }
        }
    }
}

dependencies {
    // A numeric-only Tesseract 5 pipeline is used for the fixed game counters.
    implementation("cz.adaptech.tesseract4android:tesseract4android-openmp:4.9.0")
    testImplementation("junit:junit:4.13.2")
}
