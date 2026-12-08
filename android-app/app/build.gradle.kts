import java.util.Base64

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Decode persistent PKCS#12 signing keystore so every GitHub Actions build and local build
// produces the exact same APK signature — allowing direct in-place APK updates without uninstalling.
val persistentKeystoreFile = file("autohotspot-signing.keystore")
val persistentKeystoreB64File = file("autohotspot-signing.keystore.b64")
val envKeystoreB64 = System.getenv("ANDROID_KEYSTORE_BASE64")?.trim().orEmpty()

if (envKeystoreB64.isNotEmpty()) {
    val cleanB64 = envKeystoreB64.replace("\\s+".toRegex(), "")
    persistentKeystoreFile.writeBytes(Base64.getDecoder().decode(cleanB64))
} else if (!persistentKeystoreFile.exists() && persistentKeystoreB64File.exists()) {
    val cleanB64 = persistentKeystoreB64File.readText().replace("\\s+".toRegex(), "")
    persistentKeystoreFile.writeBytes(Base64.getDecoder().decode(cleanB64))
}

android {
    namespace = "com.autohotspot.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.autohotspot.app"
        minSdk = 29 // Android 10
        targetSdk = 35 // Android 15
        versionCode = 6
        versionName = "2.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    signingConfigs {
        getByName("debug") {
            if (persistentKeystoreFile.exists()) {
                storeFile = persistentKeystoreFile
                storeType = "PKCS12"
                storePassword = System.getenv("ANDROID_STORE_PASSWORD") ?: "android"
                keyAlias = System.getenv("ANDROID_KEY_ALIAS") ?: "androiddebugkey"
                keyPassword = System.getenv("ANDROID_KEY_PASSWORD") ?: "android"
            }
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "/META-INF/versions/9/OSGI-INF/MANIFEST.MF"
        }
    }
}

dependencies {
    // Core AndroidX & Lifecycle (Pinned exact versions - OWASP A08 Software Integrity)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-service:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")

    // Jetpack Compose BOM & Material 3
    val composeBom = platform("androidx.compose:compose-bom:2024.11.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    // Jetpack DataStore (Preferences) for persisting target Bluetooth MAC & automation settings
    implementation("androidx.datastore:datastore-preferences:1.1.1")

    // Kotlin Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Hidden API Bypass (allows reflection on ITetheringConnector, TetheringManager & WifiManager on API 29-35)
    implementation("org.lsposed.hiddenapibypass:hiddenapibypass:4.3")

    // Built-In Wireless Debugging (ADB-over-TLS + SPAKE2+ Pairing) Engine — Primary for Xiaomi 13 Ultra HyperOS
    implementation("com.github.MuntashirAkon:libadb-android:3.1.1")
    implementation("org.conscrypt:conscrypt-android:2.5.3")
    implementation("org.bouncycastle:bcprov-jdk15to18:1.81")

    // Optional External Shizuku API Fallback (Stage 2)
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

configurations.all {
    exclude(group = "org.bouncycastle", module = "bcprov-jdk18on")
    exclude(group = "org.bouncycastle", module = "bcpkix-jdk18on")
}
