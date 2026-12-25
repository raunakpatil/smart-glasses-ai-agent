plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.hermesglasses.watch"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.hermesglasses" // the phone and the watch only talk to each other under the same name and signature
        minSdk = 33 // Wear OS 4, what the Galaxy Watch6 shipped with
        targetSdk = 34
        // Every build on GitHub is a version of its own, so each can update the one before. -Pbump makes a later one, for the tests.
        val build = (System.getenv("GITHUB_RUN_NUMBER") ?: "0").toInt() + (findProperty("bump") as String? ?: "0").toInt()
        versionCode = 1000 + build
        versionName = "2.4.$build"
    }

    System.getenv("HERMES_KEYSTORE")?.let { path ->
        signingConfigs.getByName("debug") { storeFile = file(path); storePassword = "android"; keyAlias = "app"; keyPassword = "android" }
    }

    // The code is shrunk, the resources aren't: Google's link looks up android_wear_capabilities by name, and shrinking removed it.
    // Both are treated the same: a watch starts a small app noticeably faster, and the tests should run what ships.
    buildTypes {
        release { isMinifyEnabled = true; signingConfig = signingConfigs.getByName("debug") }
        debug { isMinifyEnabled = true }
        all { proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt")) }
    }
    sourceSets["main"].apply { java.srcDir("../shared/java"); res.srcDir("../shared/res") }
    lint { checkReleaseBuilds = false }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.wear.compose:compose-foundation:1.4.1")
    implementation("androidx.wear.compose:compose-material:1.4.1")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.wear:wear-input:1.1.0")
    implementation("androidx.wear:wear-ongoing:1.0.0")
    // The tile
    implementation("androidx.wear.tiles:tiles:1.4.1")
    implementation("androidx.wear.protolayout:protolayout:1.2.1")
    implementation("androidx.wear.protolayout:protolayout-material:1.2.1")
    implementation("androidx.concurrent:concurrent-futures:1.2.0")
    // The phone
    implementation("com.google.android.gms:play-services-wearable:19.0.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.9.0")
}
