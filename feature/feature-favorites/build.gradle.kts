plugins {
    id("radiowave.android.feature")
}

android {
    namespace = "de.darksoon.radiowave.feature.favorites"
}

dependencies {
    implementation(project(":core:core-model"))
    implementation(project(":core:core-ui"))
    // "Remind me" in the menu of a favorite.
    implementation(project(":feature:feature-reminders"))

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
