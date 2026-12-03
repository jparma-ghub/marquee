plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.janparma.marquee"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.janparma.marquee"
        minSdk = 26
        targetSdk = 34
        // Each GitHub build gets a higher number so the in-app updater can spot it.
        val run = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 0
        versionCode = 100 + run
        versionName = "1.$run"
        // TVs are ARM; leaving out x86 keeps the download smaller.
        ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a") }
    }

    // One permanent signing key (kept in GitHub secrets, never in the repo), so each new build installs
    // over the last one and the in-app updater works. Without the secrets it falls back to a throwaway key.
    val keystorePath = System.getenv("MARQUEE_KEYSTORE_PATH")
    val keyPassword = System.getenv("MARQUEE_KEY_PASSWORD")
    signingConfigs {
        create("marquee") {
            if (keystorePath != null && keyPassword != null && file(keystorePath).exists()) {
                storeFile = file(keystorePath)
                storePassword = keyPassword
                keyAlias = "marquee"
                this.keyPassword = keyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (keystorePath != null && keyPassword != null) signingConfigs.getByName("marquee") else signingConfigs.getByName("debug")
        }
    }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    lint { abortOnError = false }
}

val media3 = "1.6.1"

dependencies {
    implementation("androidx.activity:activity-ktx:1.9.2")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("androidx.core:core-ktx:1.13.1")
    // VLC engine: the backup player for files the TV's own decoder refuses (as Stremio does on Android TV).
    implementation("org.videolan.android:libvlc-all:3.6.0")

    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-exoplayer-dash:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    // FFmpeg audio decoder (DTS, DTS-HD, TrueHD...) prebuilt by the Jellyfin project on Maven Central.
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:$media3+2")
}
