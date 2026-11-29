plugins {
    id("radiowave.android.feature")
}

// SavedTracksButton/SaveTrackButton are used by the home header and the player; a shared
// feature module avoids a home <-> player dependency.
android {
    namespace = "de.darksoon.radiowave.feature.savedtracks"
}

dependencies {
    implementation(project(":core:core-model"))
}
