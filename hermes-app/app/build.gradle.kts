plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.hermesglasses"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.hermesglasses"
        minSdk = 34 // Meta's glasses SDK needs Android 14
        targetSdk = 35
        // Every build on GitHub is a version of its own, so each can update the one before. -Pbump makes a later one, for the tests.
        val build = (System.getenv("GITHUB_RUN_NUMBER") ?: "0").toInt() + (findProperty("bump") as String? ?: "0").toInt()
        versionCode = 1000 + build
        versionName = "2.4.$build"
        // Updates come from the releases of whichever repository built the app.
        buildConfigField("String", "UPDATES", System.getenv("GITHUB_REPOSITORY")?.let { "\"https://github.com/$it/releases/\"" } ?: "\"\"")
        manifestPlaceholders["mwdat_application_id"] = "0"
        manifestPlaceholders["mwdat_client_token"] = "0"
        // Phones are arm64. The emulator checks build with -Pabi=x86_64.
        ndk { abiFilters += (findProperty("abi") as String? ?: "arm64-v8a") }
    }

    // The build server keeps one key, so a new version installs over the old one. Elsewhere Android's own test key is used.
    System.getenv("HERMES_KEYSTORE")?.let { path ->
        signingConfigs.getByName("debug") { storeFile = file(path); storePassword = "android"; keyAlias = "app"; keyPassword = "android" }
    }

    buildTypes {
        release {
            isMinifyEnabled = false // the Meta and Vosk libraries use reflection
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    packaging {
        resources.excludes += "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
        jniLibs.useLegacyPackaging = true // compressed, so the download stays under GitHub's 100 MB limit
        dex.useLegacyPackaging = true
    }
    // Shared with the watch app: what they tell each other, fonts and icons.
    sourceSets["main"].apply { java.srcDir("../shared/java"); res.srcDir("../shared/res") }
    lint { checkReleaseBuilds = false }
    buildFeatures { compose = true; buildConfig = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.all { it.testLogging { events("passed", "failed", "skipped"); setExceptionFormat("full") } }
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("io.github.webrtc-sdk:android:125.6422.07")
    // The watch
    implementation("com.google.android.gms:play-services-wearable:19.0.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.9.0")
    // The glasses' camera
    implementation("com.meta.wearable:mwdat-core:1.2.0")
    implementation("com.meta.wearable:mwdat-camera:1.2.0")
    debugImplementation("com.meta.wearable:mwdat-mockdevice:1.2.0") // simulated glasses for the emulator tests
    // The wake phrase, offline
    implementation("com.alphacephei:vosk-android:0.3.75@aar")
    implementation("net.java.dev.jna:jna:5.13.0@aar")
    // Naming everyday sounds, offline
    implementation("org.tensorflow:tensorflow-lite:2.16.1")
    // The phone's own certificate for the TV remote
    implementation("org.bouncycastle:bcpkix-jdk18on:1.78.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
