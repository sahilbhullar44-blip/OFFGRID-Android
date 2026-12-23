plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.offgrid.chat"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.offgrid.chat"
        minSdk = 26
        targetSdk = 36
        // CI sets GITHUB_RUN_NUMBER, so every GitHub build gets a higher version (0.1.<run>).
        val build = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
        versionCode = build
        // Version = 0.1.<build> up to build 100. From build 101: 0.2.0, 0.2.1 ... 0.2.99, then 0.3.0 ... 0.9.99, then 1.0.0.
        // (patch rolls over after 99; the middle number rolls over after 9 and bumps the first number.)
        versionName = if (build <= 100) {
            "0.1.$build"
        } else {
            val k = build - 101
            val minorTotal = k / 100 + 2
            "${minorTotal / 10}.${minorTotal % 10}.${k % 100}"
        }
    }

    // Fixed debug key so every CI build has the same signature and installs over the previous one.
    // This key is public on purpose. Do not use it for a Play Store release.
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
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
    }

    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.14"
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.06.00"))
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.core:core-splashscreen:1.0.1")
    implementation("androidx.activity:activity-compose:1.9.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // QR code: generating (core) and scanning (embedded scanner, no Google Play services needed)
    // File transfer between nearby phones
    implementation("com.google.android.gms:play-services-nearby:19.3.0")

    // Video: shrink before sending, and play inside the app. All on the phone, no internet.
    implementation("androidx.media3:media3-transformer:1.8.0")
    implementation("androidx.media3:media3-effect:1.8.0")
    implementation("androidx.media3:media3-common:1.8.0")
    implementation("androidx.media3:media3-exoplayer:1.8.0")
    implementation("androidx.media3:media3-ui:1.8.0")
    // the camera screen for stories
    implementation("androidx.camera:camera-camera2:1.3.4")
    implementation("androidx.camera:camera-lifecycle:1.3.4")
    implementation("androidx.camera:camera-view:1.3.4")

    implementation("com.google.zxing:core:3.5.3")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")

    testImplementation("junit:junit:4.13.2")
}
