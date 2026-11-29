plugins {
    id("radiowave.android.feature")
}

// Home-screen widget (Jetpack Glance). Own feature module like the other surfaces: it only
// needs core-data (favorites, settings), core-player (state, RadioPlayerManager, service
// start intents) and core-ui (brand colors). The app module starts the update observer.
android {
    namespace = "de.darksoon.radiowave.feature.widget"
}

dependencies {
    implementation(project(":core:core-model"))

    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.glance.material3)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
}
