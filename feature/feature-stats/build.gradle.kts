plugins {
    id("radiowave.android.feature")
}

// Listening statistics page, opened from Settings and Home.
android {
    namespace = "de.darksoon.radiowave.feature.stats"
}

dependencies {
    implementation(project(":core:core-model"))

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
