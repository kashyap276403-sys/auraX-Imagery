plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.vishnu.hub"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.vishnu.hub"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"
    }

    // Same optional signing secrets as the main app (debug build usi key se sign).
    signingConfigs {
        val keystorePath = System.getenv("VISHNU_KEYSTORE_PATH")
        if (!keystorePath.isNullOrBlank() && file(keystorePath).exists()) {
            getByName("debug") {
                storeFile = file(keystorePath)
                storePassword = System.getenv("VISHNU_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("VISHNU_KEY_ALIAS")
                keyPassword = System.getenv("VISHNU_KEY_PASSWORD")
            }
        }
    }

    lint { checkReleaseBuilds = false }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":hubproto"))
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-service:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    val camerax = "1.4.0"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
}
