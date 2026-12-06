import java.util.Properties

/** Routing servers from local.properties (not in git) or the environment; empty = FOSSGIS only. */
fun routingUrls(): String {
    val local = Properties().apply {
        rootProject.file("local.properties").takeIf { it.exists() }?.reader()?.use { load(it) }
    }
    return (local.getProperty("drivr.routingUrls") ?: System.getenv("DRIVR_ROUTING_URLS") ?: "")
        .replace("\\", "").replace("\"", "").trim()
}

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.paparazzi)
}

android {
    namespace = "app.drivr"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.drivr"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"

        // Routing: Valhalla servers in order of preference, comma separated. Set
        // drivr.routingUrls in local.properties (or DRIVR_ROUTING_URLS in CI) to your own server
        // (see routing/ in the repo) or Stadia Maps (https://api.stadiamaps.com/route/v1?api_key=...).
        // The free FOSSGIS demo server is always added as the last resort (RoutingConfig).
        buildConfigField("String", "ROUTING_URLS", "\"${routingUrls()}\"")
    }

    // One fixed debug key in the repo, so every test APK (from any machine or from CI) installs as
    // an update over the previous one: no uninstall, so settings and recorded trips stay.
    // Not a secret: it's Android's standard debug key setup. Use a real key before publishing.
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
            // Debug-signed so CI artifacts install directly; swap for a real key before publishing.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    // The map style lives at the repo root so web, Android and iOS share one file.
    sourceSets {
        getByName("main") { assets.directories.add("../../style") }
    }
    androidResources {
        ignoreAssetsPattern = "!*.py"
    }
    packaging {
        resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" }
        // Vosk's speech engine only for phones (ARM); saves ~20 MB. On x86 emulators voice
        // commands report "not available on this device".
        jniLibs { excludes += setOf("lib/x86/libvosk.so", "lib/x86_64/libvosk.so") }
    }
}

dependencies {
    coreLibraryDesugaring(libs.desugar.jdk.libs)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.ferrostar.core)
    implementation(libs.ferrostar.ui.compose)
    implementation(libs.ferrostar.ui.maplibre)
    implementation(libs.maplibre.compose)

    // AR junction view: plain CameraX (Apache-2.0), no ARCore / Play Services.
    implementation(libs.camerax.camera2)
    implementation(libs.camerax.lifecycle)
    implementation(libs.camerax.view)

    // "Hey Drivr" voice commands: Vosk offline speech recognition (Apache-2.0, no key, no cloud).
    implementation(libs.vosk.android)

    // Android Auto: the Car App Library (navigation templates) and Ferrostar's mapping of trip
    // state onto it (maneuver icons, lanes, travel estimates, the car's NavigationManager).
    implementation(libs.car.app)
    implementation(libs.ferrostar.car.app)

    implementation(platform(libs.okhttp.bom))
    implementation(libs.okhttp)

    testImplementation(libs.junit)
    testImplementation(libs.kxml2) // XmlPullParser for the NDW parser tests
    testImplementation(libs.orgjson) // real org.json for the Overpass/Photon parser tests
    testImplementation(libs.sqlite.jdbc) // real SQLite + FTS4 for the offline search tests
}
