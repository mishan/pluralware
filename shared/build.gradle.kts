plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "org.foggyden.pluralware.shared"
    compileSdk = 36

    defaultConfig {
        // Lowest of the consuming apps (mobile is API 26). Watch app pins its own
        // minSdk = 30 for Wear OS 3.
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    // Coroutines — the PluralKitClient interface exposes suspend functions, so we re-export
    // coroutines-core via `api` to spare every consumer module the explicit import.
    api(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)

    // The screen ViewModels both apps share (ui/viewmodel) are AndroidX
    // ViewModels, so their type is part of this module's API.
    api(libs.androidx.lifecycle.viewmodel.ktx)

    // Hand-rolled PluralKit v2 HTTP client.
    implementation(libs.retrofit)
    implementation(libs.retrofit.kotlinx.serialization.converter)
    implementation(libs.okhttp)
    implementation(libs.okhttp.logging.interceptor)
    implementation(libs.kotlinx.serialization.json)

    // Encrypted token storage. API-side abstraction lives here; both apps consume it.
    implementation(libs.androidx.security.crypto)

    // Friend notifications: Web Push encryption. Exclude the JVM `tink`, which
    // clashes class-for-class with tink-android (see libs.versions.toml).
    implementation(libs.tink.apps.webpush) {
        exclude(group = "com.google.crypto.tink", module = "tink")
    }
    implementation(libs.tink.android)

    // Wearable Data Layer — used by TokenHandoff to ferry the token phone→watch.
    // Each consuming app also declares this so it can use the API directly
    // (mobile pushes; wear's listener service extends WearableListenerService).
    implementation(libs.play.services.wearable)
    implementation(libs.kotlinx.coroutines.play.services)

    testImplementation(libs.junit)
    testImplementation(libs.mockk)
    testImplementation(libs.turbine)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}

// The announcement fixtures live with the relay, whose tests read them too; a change to them
// alone must rerun these tests.
tasks.withType<Test>().configureEach {
    val fixtures = rootProject.file("relay/test/fixtures/announcements.json")
    // By content, not where the checkout is, so the build cache still serves other checkouts.
    inputs.file(fixtures).withPathSensitivity(PathSensitivity.NONE).withPropertyName("announcementFixtures")
    jvmArgumentProviders += CommandLineArgumentProvider { listOf("-Dpluralware.announcementFixtures=${fixtures.absolutePath}") }
    val fronts = rootProject.file("web-receiver/test/fixtures/fronts.json")
    inputs.file(fronts).withPathSensitivity(PathSensitivity.NONE).withPropertyName("frontFixtures")
    jvmArgumentProviders += CommandLineArgumentProvider { listOf("-Dpluralware.frontFixtures=${fronts.absolutePath}") }
}
