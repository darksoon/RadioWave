plugins {
    id("radiowave.android.feature")
}

android {
    namespace = "de.darksoon.radiowave.feature.home"
}

// core-data, core-player and core-ui come transitively from the feature
// convention plugin — only declare additional/non-convention deps here.
dependencies {
    implementation(project(":core:core-model"))
    // Started and new episodes on Home.
    implementation(project(":core:core-podcast"))
    // Header der Startseite enthält den "Gemerkte Titel"-Knopf.
    implementation(project(":feature:feature-savedtracks"))

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    // Compose UI tests on the JVM (Robolectric), run with the other unit tests.
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.ui.test.junit4)
}

// Pictures of Home drawn by HomeScreenshotsTest; PR CI keeps them as an artifact.
tasks.withType<Test>().matching { it.name == "testDebugUnitTest" }.configureEach {
    outputs.dir(layout.buildDirectory.dir("outputs/home-screenshots"))
}
