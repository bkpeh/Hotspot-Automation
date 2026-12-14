import java.util.Base64

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("jacoco")
}

// Decode dedicated publisher PKCS#12 signing keystore (V1 + V2 signing enabled)
val persistentKeystoreFile = file("autohotspot-signing.keystore")
val persistentKeystoreB64File = file("autohotspot-signing.keystore.b64")
val envKeystoreB64 = System.getenv("ANDROID_KEYSTORE_BASE64")?.trim().orEmpty()

if (envKeystoreB64.isNotEmpty()) {
    val cleanB64 = envKeystoreB64.replace("\\s+".toRegex(), "")
    persistentKeystoreFile.writeBytes(Base64.getDecoder().decode(cleanB64))
} else if (persistentKeystoreB64File.exists()) {
    val cleanB64 = persistentKeystoreB64File.readText().replace("\\s+".toRegex(), "")
    persistentKeystoreFile.writeBytes(Base64.getDecoder().decode(cleanB64))
}

android {
    namespace = "com.autohotspot.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.autohotspot.app"
        minSdk = 26 // Android 8.0 Oreo through Android 15 (API 26–35)
        targetSdk = 35 // Android 15
        versionCode = 13
        versionName = "3.5.0"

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
                enableV1Signing = true
                enableV2Signing = true
            }
        }
        create("releaseSigned") {
            if (persistentKeystoreFile.exists()) {
                storeFile = persistentKeystoreFile
                storeType = "PKCS12"
                storePassword = System.getenv("ANDROID_STORE_PASSWORD") ?: "android"
                keyAlias = System.getenv("ANDROID_KEY_ALIAS") ?: "androiddebugkey"
                keyPassword = System.getenv("ANDROID_KEY_PASSWORD") ?: "android"
                enableV1Signing = true
                enableV2Signing = true
            }
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
            enableUnitTestCoverage = true
        }
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = signingConfigs.getByName("releaseSigned")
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
    // Pure AndroidX & Jetpack Compose dependencies (Zero ADB, zero HiddenApiBypass, zero network libraries)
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

    // Unit Test Suite for automated internal verification
    testImplementation("junit:junit:4.13.2")

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

tasks.register<JacocoReport>("jacocoTestReport") {
    dependsOn("testDebugUnitTest")
    reports {
        xml.required.set(true)
        html.required.set(true)
    }
    val fileFilter = listOf(
        "**/R.class",
        "**/R$*.class",
        "**/BuildConfig.*",
        "**/Manifest*.*",
        "**/*Test*.*"
    )
    val kotlinDebugTree = fileTree("${layout.buildDirectory.get().asFile}/tmp/kotlin-classes/debug") {
        exclude(fileFilter)
    }
    sourceDirectories.setFrom(files("${project.projectDir}/src/main/java"))
    classDirectories.setFrom(files(kotlinDebugTree))
    executionData.setFrom(
        fileTree(layout.buildDirectory.get().asFile) {
            include("jacoco/testDebugUnitTest.exec", "outputs/unit_test_code_coverage/debugUnitTest/testDebugUnitTest.exec")
        }
    )
}
