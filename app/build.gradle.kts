plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.matchcoach.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.matchcoach.app"
        minSdk = 26
        targetSdk = 34
        versionCode = (System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1)
        versionName = "1.${System.getenv("GITHUB_RUN_NUMBER") ?: "0"}"
        // Galaxy S25 Ultra (and every modern phone) is arm64 — keeps the APK small.
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    // Optional permanent signing key (GitHub secrets) so new APKs install over old ones.
    val ksFile = System.getenv("MC_KEYSTORE")?.let { file(it) }
    signingConfigs {
        create("release") {
            if (ksFile != null && ksFile.exists()) {
                storeFile = ksFile
                storePassword = System.getenv("MC_KEY_PASS")
                keyAlias = "matchcoach"
                keyPassword = System.getenv("MC_KEY_PASS")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (ksFile != null && ksFile.exists()) signingConfigs.getByName("release")
            else signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
    androidResources { noCompress += listOf("onnx") }
    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    // On-device inference (CPU / XNNPACK / NNAPI execution providers)
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.20.0")
}
