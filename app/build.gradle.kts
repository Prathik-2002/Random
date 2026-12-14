plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.prathik.duoreader"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.prathik.duoreader"
        minSdk = 26
        targetSdk = 34
        versionCode = 2
        versionName = "2.0"
        // Phones only (keeps the app smaller).
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }
    buildTypes {
        release { isMinifyEnabled = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    // Offline neural text-to-speech (Kokoro voice) and its phonemizer.
    // Downloaded into app/libs by the GitHub build (see .github/workflows/build.yml).
    implementation(files("libs/sherpa-onnx-2.0.4.aar"))
    implementation(files("libs/piper-phonemize-1.6.1.aar"))
    // Unpacks the voice model (.tar.bz2) after it's downloaded on the phone.
    implementation("org.apache.commons:commons-compress:1.27.1")
}
