plugins {
    id("radiowave.android.feature")
}

android {
    namespace = "de.darksoon.radiowave.feature.settings"
}

// core-data, core-player and core-ui come transitively from the feature
// convention plugin — only declare additional/non-convention deps here.
dependencies {
    implementation(project(":core:core-model"))
    implementation(project(":core:core-database"))
    implementation(libs.androidx.appcompat)
    // AudioOutputButton (entry "Audio output", category car & devices).
    implementation(project(":feature:feature-player"))
    // Names of the music apps for the song search.
    implementation(project(":feature:feature-savedtracks"))
    // OPML export/import of the podcast list (entry in Storage & Data).
    implementation(project(":feature:feature-podcasts"))

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
