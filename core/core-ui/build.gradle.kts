plugins {
    id("radiowave.android.library.compose")
    id("radiowave.hilt")
}

android {
    namespace = "de.darksoon.radiowave.core.ui"
}

dependencies {
    implementation(project(":core:core-model"))
    implementation(project(":core:core-player"))
    
    api(libs.androidx.material3)
    api(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    // Homepage logo fallback fetches pages/images itself (public-address DNS + checks).
    implementation(libs.okhttp)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}
