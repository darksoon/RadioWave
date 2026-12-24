plugins {
    id("radiowave.android.feature")
}

android {
    namespace = "de.darksoon.radiowave.feature.player"
}

// core-data, core-player and core-ui come transitively from the feature
// convention plugin — only declare additional/non-convention deps here.
dependencies {
    implementation(project(":core:core-model"))
    implementation(project(":core:core-cast"))
    // Save track / saved tracks buttons in the player.
    implementation(project(":feature:feature-savedtracks"))
    // "Remind me" button for the current station.
    implementation(project(":feature:feature-reminders"))

    implementation(libs.media3.cast)
    // Dark theme for the Cast button.
    implementation(libs.androidx.appcompat)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
