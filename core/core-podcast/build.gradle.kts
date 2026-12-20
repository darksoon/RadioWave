plugins {
    id("radiowave.android.library")
    id("radiowave.hilt")
    id("radiowave.android.room")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// Podcasts: own Room database (PodcastDatabase, independent of RadioWaveDatabase), RSS/OPML
// parsing, iTunes podcast search and a separate, slim Media3 playback service. Kept apart
// from the live-radio player on purpose (no reconnect/failover/ICY logic needed here).
android {
    namespace = "de.darksoon.radiowave.core.podcast"
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(project(":core:core-model"))
    implementation(project(":core:core-data"))
    // Shared OkHttpClient and Json singletons.
    implementation(project(":core:core-network"))
    // PlaybackCoordinator + PlayerController (pause the radio when a podcast starts).
    implementation(project(":core:core-player"))

    implementation(libs.bundles.media3)
    implementation(libs.media3.datasource.okhttp)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    // Episode downloads (see PodcastDownloadManager for why WorkManager).
    api(libs.androidx.work.runtime.ktx)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.androidx.work.testing)
}
