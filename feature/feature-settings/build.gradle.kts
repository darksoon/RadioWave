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
    // OPML export/import of the podcast list (entry in Storage & Data).
    implementation(project(":feature:feature-podcasts"))
    // Cleanup rules of the podcast downloads.
    implementation(project(":core:core-podcast"))
    // Full backup.
    implementation(project(":core:core-backup"))
    // QR code for pairing devices: shown and scanned on the device itself.
    implementation(libs.zxing.embedded)
    // Overview of the programme reminders.
    implementation(project(":feature:feature-reminders"))

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
