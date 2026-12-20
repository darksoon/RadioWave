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
}
