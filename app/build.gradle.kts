plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.anik.notetaker"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.anik.notetaker"
        // Xiaomi Pad 7 ships with Android 15 (HyperOS 2), so we can target modern APIs only.
        minSdk = 35
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        // One key for local and cloud builds, so every build installs over the previous one.
        // Locally: ~/.android/debug.keystore. On GitHub Actions: decoded from a repo secret.
        create("personal") {
            storeFile = file(System.getenv("NT_KEYSTORE") ?: "${System.getProperty("user.home")}/.android/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("personal")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Xiaomi Pad 7 (Snapdragon 7+ Gen 3) is arm64 only: drop other CPUs' native libraries.
            ndk { abiFilters += "arm64-v8a" }
        }
        debug {
            applicationIdSuffix = ".debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.09.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("androidx.exifinterface:exifinterface:1.4.2")

    // Jetpack Ink: low-latency front-buffered stylus rendering, pressure/tilt brushes, geometry.
    val ink = "1.0.0"
    implementation("androidx.ink:ink-authoring:$ink")
    implementation("androidx.ink:ink-brush:$ink")
    implementation("androidx.ink:ink-geometry:$ink")
    implementation("androidx.ink:ink-rendering:$ink")
    implementation("androidx.ink:ink-strokes:$ink")
    implementation("androidx.ink:ink-storage:$ink")
    implementation("androidx.input:input-motionprediction:1.0.1")

    // Local database (notebooks, pages, full-text search index).
    val room = "2.8.5"
    implementation("androidx.room:room-runtime:$room")
    implementation("androidx.room:room-ktx:$room")
    ksp("androidx.room:room-compiler:$room")

    // On-device handwriting recognition (search + convert to text).
    implementation("com.google.mlkit:digital-ink-recognition:19.0.0")
    // Camera document scanner (edge detection, crop, perspective) + OpenCV enhancement engine.
    implementation("com.google.android.gms:play-services-mlkit-document-scanner:16.0.0")
    implementation("org.opencv:opencv:4.14.0")

    // Live collaboration: Supabase REST + Realtime WebSocket (see collab/Supabase.kt).
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Google sign-in (Android account picker) for the collaboration account.
    implementation("androidx.credentials:credentials:1.5.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.5.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")

    // AI study assistant (optional; uses your own Anthropic API key).
    implementation("com.anthropic:anthropic-java:3.7.0")

    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
}
