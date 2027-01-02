import com.android.build.api.variant.BuildConfigField

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.compose.compiler)
    // Consumer side of baseline profile generation. Together with the
    // `baselineProfile` dependency below, this plugin (a) wires the
    // :baselineprofile producer into our release variant and (b) auto-creates
    // helper variants like `nonMinifiedRelease` that the producer actually
    // runs against.
    alias(libs.plugins.androidx.baselineprofile)
}

android {
    namespace = "org.foggyden.pluralware.wear"
    compileSdk = 36

    defaultConfig {
        applicationId = "org.foggyden.pluralware"
        minSdk = 30 // Wear OS 3 (API 30) per project decision.
        targetSdk = 36
        versionCode = rootProject.extra["wearVersionCode"] as Int
        versionName = rootProject.extra["appVersionName"] as String
        // BENCHMARK is off in production builds. The baselineprofile plugin
        // generates a `nonMinifiedRelease` variant that the profile producer
        // runs against; we flip BENCHMARK on for just that variant below so
        // the producer drives the real screens (MockPluralKitClient +
        // pre-seeded InMemoryTokenStore) without a paired phone.
        buildConfigField("boolean", "BENCHMARK", "false")
    }

    // Release signing comes from PLURALWARE_KEYSTORE (an absolute path),
    // PLURALWARE_KEYSTORE_PASSWORD and PLURALWARE_KEY_ALIAS. Both apps
    // must use the same key, or the Data Layer won't connect them. Without it,
    // release builds come out unsigned instead of failing.
    val keystore = providers.environmentVariable("PLURALWARE_KEYSTORE").orNull
    if (keystore != null) {
        signingConfigs.create("release") {
            storeFile = file(keystore)
            storePassword = providers.environmentVariable("PLURALWARE_KEYSTORE_PASSWORD").get()
            keyAlias = providers.environmentVariable("PLURALWARE_KEY_ALIAS").get()
            keyPassword = storePassword
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
        debug {
            applicationIdSuffix = ".debug"
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // Robolectric UI tests need the app's resources (strings, themes).
    testOptions { unitTests.isIncludeAndroidResources = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions { jvmTarget = "17" }
}

androidComponents {
    // The producer (:baselineprofile) runs against `nonMinifiedRelease`, a
    // release-without-R8 variant the baselineprofile plugin auto-creates.
    // Flip BENCHMARK on there so MainActivity short-circuits to mock data and
    // the macrobenchmark can actually exercise the scroll paths.
    onVariants(selector().withBuildType("nonMinifiedRelease")) { variant ->
        variant.buildConfigFields?.put(
            "BENCHMARK",
            BuildConfigField(
                "boolean",
                "true",
                "Enabled in the baseline-profile producer variant.",
            ),
        )
    }
}

dependencies {
    implementation(project(":shared"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material.icons.core)
    debugImplementation(libs.androidx.compose.ui.tooling)

    // Wear Compose.
    implementation(libs.androidx.wear.compose.foundation)
    implementation(libs.androidx.wear.compose.material)
    implementation(libs.androidx.wear.compose.navigation)
    implementation(libs.androidx.wear.tooling.preview)

    // Token handoff via Wearable Data Layer.
    implementation(libs.play.services.wearable)
    implementation(libs.kotlinx.coroutines.play.services)

    // Complication data source + update requester (LONG_TEXT fronter complication).
    implementation(libs.androidx.wear.watchface.complications.data.source)

    // Tiles (fronter tile) — ProtoLayout layout + Material components.
    implementation(libs.androidx.wear.tiles)
    implementation(libs.androidx.wear.tiles.material)
    implementation(libs.androidx.wear.protolayout)
    implementation(libs.androidx.wear.protolayout.material)
    // SuspendToFutureAdapter: lets the TileService answer requests from a coroutine.
    implementation(libs.androidx.concurrent.futures.ktx)
    implementation(libs.androidx.wear.remote.interactions)

    // Encrypted token storage.
    implementation(libs.androidx.security.crypto)

    // Installs the AOT-compiled baseline profile recorded by :baselineprofile.
    // Required for ART to apply the profile on first launch.
    implementation(libs.androidx.profileinstaller)

    // Producer hookup: tells the consumer plugin where the profile comes from.
    "baselineProfile"(project(":baselineprofile"))


    testImplementation(libs.junit)
    testImplementation(libs.mockk)
    testImplementation(libs.turbine)
    testImplementation(libs.kotlinx.coroutines.test)

    // UI tests (src/testDebug): the real screens, rendered on the JVM by
    // Robolectric. Debug only, since they need the test activity that
    // ui-test-manifest adds to the debug manifest.
    testDebugImplementation(platform(libs.androidx.compose.bom))
    testDebugImplementation(libs.robolectric)
    testDebugImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    // Draws the tile. Its resources have to be in the app for a test to use it; Guava doesn't,
    // and there it would take ListenableFuture away from the app's own code.
    debugImplementation(libs.androidx.wear.tiles.renderer) { exclude(group = "com.google.guava", module = "guava") }
    testDebugImplementation(libs.guava)
    // README screenshots (see tools/screenshots.sh).
    testDebugImplementation(libs.roborazzi)
    testDebugImplementation(libs.roborazzi.compose)
}

// README screenshots: `-Pscreenshots=DIR` has the screenshot scenes (in
// src/testDebug, skipped otherwise) render into DIR. Run them through
// tools/screenshots.sh, which fixes the clock they show.
val screenshotsDir = providers.gradleProperty("screenshots").map { rootProject.file(it).absolutePath }
tasks.withType<Test>().configureEach {
    screenshotsDir.orNull?.let { dir ->
        systemProperty("pluralware.screenshots", dir)
        systemProperty("roborazzi.test.record", "true")
        // The pictures are the point, and they're written outside the task's outputs.
        outputs.upToDateWhen { false }
        outputs.cacheIf { false }
    }
}
