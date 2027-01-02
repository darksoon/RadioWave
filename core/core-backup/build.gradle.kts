plugins {
    id("radiowave.android.library")
    id("radiowave.hilt")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// Full backup: one file with settings, favorites, saved songs, podcasts, alarm and reminders.
// On top of the modules that own this data, which know nothing about it.
android {
    namespace = "de.darksoon.radiowave.core.backup"
}

dependencies {
    implementation(project(":core:core-model"))
    implementation(project(":core:core-data"))
    implementation(project(":core:core-database"))
    implementation(project(":core:core-player"))
    implementation(project(":core:core-podcast"))

    implementation(libs.kotlinx.coroutines.android)
    // Supertypes of the databases.
    implementation(libs.bundles.room)
    // Sync between devices.
    implementation(libs.okhttp)
    implementation(libs.androidx.work.runtime.ktx)
    // Part of BackupFile.
    api(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.bundles.media3)
}
