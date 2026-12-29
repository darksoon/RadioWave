plugins {
    id("radiowave.android.feature")
}

// Programme reminders: editor (player, favourites) and overview (settings); a shared module
// like feature-savedtracks, so those features don't depend on each other.
android {
    namespace = "de.darksoon.radiowave.feature.reminders"
}

dependencies {
    implementation(project(":core:core-model"))
}
