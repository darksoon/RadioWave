plugins {
    id("radiowave.android.feature")
}

// Podcasts tab: library, iTunes search, RSS link, podcast detail, episode player and the
// OPML backup row used by the settings screen.
android {
    namespace = "de.darksoon.radiowave.feature.podcasts"
}

dependencies {
    implementation(project(":core:core-podcast"))
    implementation(project(":core:core-model"))

    testImplementation(libs.junit)
    // Compose UI tests on the JVM (Robolectric), run with the other unit tests.
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.ui.test.junit4)
}
